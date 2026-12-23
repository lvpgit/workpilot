"""用同一批问题对比稠密、稀疏、RRF 混合召回，以及混合召回后的本地重排。"""

import argparse
from collections.abc import Callable
from pathlib import Path
from statistics import median
from time import perf_counter
from typing import TypeVar

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import RagDataset, load_dataset
from evaluation.rag.experiments import FINAL_K, TOP_K
from evaluation.rag.retrieval.evaluator import evaluate_run
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun, chunk_ids

STRATEGIES = {
    "dense": "A 稠密",
    "sparse": "B 稀疏",
    "hybrid": "C 混合 RRF",
    "rerank": "D 混合 RRF + 重排",
}
T = TypeVar("T")


def _timed(function: Callable[..., T], *args: object) -> tuple[T, float]:
    """用 args 调用指定函数，返回结果与本步骤耗时（毫秒），让多组能复用同一次调用。"""
    start = perf_counter()
    result = function(*args)
    return result, (perf_counter() - start) * 1000


def collect_runs(dataset: RagDataset) -> dict[str, RetrievalRun]:
    """对题集中应检索的原问题采集四组排名，返回可交给现有评测器的分组记录。"""
    from app.config import config
    from app.rag.embedding_client import embed_sparse_text, embed_text
    from app.rag.reranker import rerank_knowledge_with_model
    from app.rag.vector_store import search_hybrid_chunks, search_similar_chunks, search_sparse_chunks

    runs = {
        name: RetrievalRun(
            split=dataset.split, corpus_version=dataset.corpus_version,
            collection=config.qdrant_collection, top_k=TOP_K,
            hybrid_enabled=name in ("hybrid", "rerank"), sparse_only=name == "sparse",
            rerank_provider="model" if name == "rerank" else None,
            rerank_top_n=FINAL_K if name == "rerank" else None, results=[],
        )
        for name in STRATEGIES
    }
    cases = [case for case in dataset.cases if case.gold.should_retrieve]
    for index, case in enumerate(cases, 1):
        query = case.input.question
        try:
            # 每题只编码一次。三条召回链路共用相同输入，不使用各自的分数阈值。
            dense, dense_ms = _timed(embed_text, query)
            sparse, sparse_ms = _timed(embed_sparse_text, query)
            a, a_ms = _timed(search_similar_chunks, dense, TOP_K)
            b, b_ms = _timed(search_sparse_chunks, sparse, TOP_K)
            c, c_ms = _timed(search_hybrid_chunks, dense, sparse, TOP_K)

            # D 只能重排 C 的候选，不重新检索，也不把模型异常降级为 C 的结果。
            d, d_ms = _timed(rerank_knowledge_with_model, query, c, FINAL_K)
            a_ids, b_ids, c_ids, d_ids = map(chunk_ids, (a, b, c, d))
            if len(d_ids) != min(FINAL_K, len(c_ids)) or len(set(d_ids) & set(c_ids)) != len(d_ids):
                raise ValueError("重排结果数量不正确，或包含重复、候选集以外的片段")

            # 各组只累计自身依赖的步骤，不能把 A、B 的单独查询耗时算到 C、D 中。
            hybrid_ms = dense_ms + sparse_ms + c_ms
            for name, raw, final, elapsed in [
                ("dense", a_ids, a_ids, dense_ms + a_ms),
                ("sparse", b_ids, b_ids, sparse_ms + b_ms),
                ("hybrid", c_ids, c_ids, hybrid_ms),
                ("rerank", c_ids, d_ids, hybrid_ms + d_ms),
            ]:
                runs[name].results.append(RetrievalRecord(
                    case_id=case.id, case_type=case.case_type, query=query,
                    raw_ranking=raw, filtered_ranking=raw, final_ranking=final,
                    rerank_fallback=False, latency_ms=round(elapsed, 2),
                ))
        except Exception as error:
            raise RuntimeError(f"消融实验在 {case.id} 失败：{error}") from error
        print(f"[{index}/{len(cases)}] {case.id}", flush=True)
    return runs


def comparison_table(
    dataset: RagDataset, runs: dict[str, RetrievalRun], corpus: list[KnowledgeContextItem],
) -> str:
    """按同一套题集和生效语料给四组排名评分，返回候选、最终指标和逐题得失的对照表。"""
    lines = [
        "# 检索策略消融实验", "",
        f"候选最多 {TOP_K} 条，最终统一比较前 {FINAL_K} 条。D 直接重排 C 的候选。",
        "耗时为各自编码、查询及可选重排步骤之和的中位数，不含答案生成。", "",
        f"| 组别 | 召回率@{TOP_K} | 命中率@{FINAL_K} | 查准率@{FINAL_K} | 召回率@{FINAL_K} | MRR@{FINAL_K} "
        f"| nDCG@{FINAL_K} | 证据覆盖率@{FINAL_K} | 证据齐全 | 耗时 |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    scores = {}
    for name, label in STRATEGIES.items():
        run = runs[name]
        full = evaluate_run(dataset, run, corpus)
        if full.pending or full.unknown_chunk_ids or full.missing_rankings or full.fallback_cases:
            raise ValueError(f"{label} 存在待核对的证据、语料外片段、缺失排名或重排回退，不能直接比较")
        # 不重排的组保存了完整候选，评分时也必须截为 Top 3，不能拿前十名与前三名比较。
        final = evaluate_run(dataset, run, corpus, k=FINAL_K).stages["final"]
        scores[name] = final.by_case
        avg = final.averages
        complete = sum(row["EvidenceCoverage"] == 1 for row in final.by_case.values())
        lines.append(
            f"| {label} | {full.stages['raw'].averages['Recall']:.1%} | {avg['HitRate']:.1%} "
            f"| {avg['Precision']:.1%} | {avg['Recall']:.1%} | {avg['MRR']:.3f} | {avg['nDCG']:.3f} "
            f"| {avg['EvidenceCoverage']:.1%} | {complete}/{len(final.by_case)} "
            f"| {median(row.latency_ms for row in run.results):.1f} ms |"
        )

    # 只列出证据覆盖率发生变化的题，区分混合召回与重排各自带来的收益和损失。
    for left, right, title in [
        ("dense", "hybrid", "加入稀疏召回并融合（A → C）"),
        ("hybrid", "rerank", "加入重排（C → D）"),
    ]:
        lines.extend(["", f"## {title}", ""])
        changes = []
        for case_id, row in scores[left].items():
            before = row["EvidenceCoverage"]
            after = scores[right][case_id]["EvidenceCoverage"]
            if before != after:
                changes.append(f"- {case_id}：{before:.1%} → {after:.1%}")
        lines.extend(changes or ["最终证据覆盖率无变化。"])
    return "\n".join(lines) + "\n"


def main() -> None:
    """从命令行读取题集和可选输出目录，保存四组可复评的排名 JSON 及 Markdown 对照表。"""
    parser = argparse.ArgumentParser(description="比较稠密、稀疏、混合检索和本地重排")
    parser.add_argument("path", nargs="?", type=Path, default=DATASETS_DIR / "dev-workpilot.json")
    parser.add_argument("--output-dir", type=Path, help="另存本次实验，不覆盖以往结果")
    args = parser.parse_args()
    from evaluation.rag.core.corpus import load_corpus

    dataset = load_dataset(args.path)
    corpus = load_corpus()
    runs = collect_runs(dataset)
    table = comparison_table(dataset, runs, corpus)
    output = args.output_dir or OUTPUTS_DIR / f"{args.path.stem}-ablation"
    output.mkdir(parents=True, exist_ok=True)
    for name, run in runs.items():
        (output / f"{name}.json").write_text(run.model_dump_json(by_alias=True, indent=2), encoding="utf-8")
    (output / "comparison.md").write_text(table, encoding="utf-8")
    print(table)
    print(f"结果目录：{output}")


if __name__ == "__main__":
    main()
