"""固定同一份混合召回排名，比较送入本地重排模型的候选数量对最终 Top 3 的影响。"""

import argparse
from pathlib import Path
from statistics import median
from time import perf_counter

from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import RagDataset, load_dataset
from evaluation.rag.experiments import FINAL_K
from evaluation.rag.retrieval.evaluator import EvaluationResult, evaluate_run
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun, chunk_ids

CANDIDATE_SIZES = (5, 10, 20, 30)


def collect_runs(dataset: RagDataset) -> tuple[dict[int, RetrievalRun], dict[int, list[float]]]:
    """对题集里需要检索的原问题各查一次库，返回各组排名和逐题重排耗时（毫秒）。"""
    from app.config import config
    from app.rag.embedding_client import embed_sparse_text, embed_text
    from app.rag.reranker import rerank_knowledge_with_model
    from app.rag.vector_store import search_hybrid_chunks

    runs = {
        n: RetrievalRun(
            split=dataset.split, corpus_version=dataset.corpus_version,
            collection=config.qdrant_collection, hybrid_enabled=True, top_k=n,
            rerank_provider="model", rerank_top_n=FINAL_K, results=[],
        )
        for n in CANDIDATE_SIZES
    }
    times = {n: [] for n in runs}
    cases = [case for case in dataset.cases if case.gold.should_retrieve]
    for index, case in enumerate(cases):
        query = case.input.question
        try:
            # Qdrant 的预取深度也随 top_k 改变。只查最大窗口，避免每组拿到不同的 RRF 排名。
            start = perf_counter()
            pool = search_hybrid_chunks(embed_text(query), embed_sparse_text(query), max(runs))
            search_ms = (perf_counter() - start) * 1000
            ids = chunk_ids(pool)
            if len(set(ids)) != max(runs) or len(ids) != max(runs):
                raise ValueError(f"需要 {max(runs)} 个不同的候选片段，实际返回 {len(set(ids))} 个")

            # 首次加载模型不计时，逐题轮换执行顺序，避免固定让同一组先运行。
            if index == 0:
                rerank_knowledge_with_model(query, pool[:FINAL_K], top_n=FINAL_K)
            shift = index % len(runs)
            for n in CANDIDATE_SIZES[shift:] + CANDIDATE_SIZES[:shift]:
                start = perf_counter()
                final = rerank_knowledge_with_model(query, pool[:n], top_n=FINAL_K)
                elapsed = (perf_counter() - start) * 1000
                final_ids = chunk_ids(final)
                if len(final_ids) != FINAL_K or len(set(final_ids) & set(ids[:n])) != FINAL_K:
                    raise ValueError(f"Top {n} 重排未返回 {FINAL_K} 个不同的组内片段")
                times[n].append(elapsed)
                # 混合检索不按向量相似度二次过滤。重排异常直接停止，不用回退结果充当实验数据。
                runs[n].results.append(RetrievalRecord(
                    case_id=case.id, case_type=case.case_type, query=query,
                    raw_ranking=ids[:n], filtered_ranking=ids[:n], final_ranking=final_ids,
                    rerank_fallback=False, latency_ms=round(search_ms + elapsed, 2),
                ))
        except Exception as error:
            raise RuntimeError(f"候选数实验在 {case.id} 失败：{error}") from error
        print(f"[{index + 1}/{len(cases)}] {case.id}", flush=True)
    return runs, times


def comparison_table(results: dict[int, EvaluationResult], times: dict[int, list[float]]) -> str:
    """将各组评分和耗时整理为 Markdown，对比相对最小候选组的逐题证据得失。"""
    baseline = results[min(results)].stages["final"].by_case
    lines = [
        "# 候选数量对照实验", "",
        f"固定同一份 RRF Top {max(results)}，分别重排前 N 条。质量指标按 {len(baseline)} 道可评题宏平均，"
        f"重排中位耗时按 {len(times[min(results)])} 次实际查询统计，不含模型预热和公共召回。", "",
        f"| N | 召回率@N | 候选证据覆盖率@N | 最终证据覆盖率@{FINAL_K} | 最终证据齐全题数 | nDCG@{FINAL_K} | 重排中位耗时 |",
        "|---:|---:|---:|---:|---:|---:|---:|",
    ]
    changes = []
    for n, result in results.items():
        raw = result.stages["raw"].averages
        final = result.stages["final"]
        complete = sum(row["EvidenceCoverage"] == 1 for row in final.by_case.values())
        lines.append(
            f"| {n} | {raw['Recall']:.1%} | {raw['EvidenceCoverage']:.1%} | "
            f"{final.averages['EvidenceCoverage']:.1%} | {complete}/{len(baseline)} | "
            f"{final.averages['nDCG']:.3f} | {median(times[n]):.1f} ms |"
        )
        # 平均分可能不变，但改善和退化的题不一定相同。
        for case_id, scores in final.by_case.items():
            before = baseline[case_id]["EvidenceCoverage"]
            after = scores["EvidenceCoverage"]
            if before != after:
                changes.append(f"- N={n}，{case_id}：{before:.1%} → {after:.1%}")
    lines.extend(["", f"## 相对 N={min(results)} 的最终证据覆盖率变化", "", *(changes or ["无变化。"])])
    return "\n".join(lines) + "\n"


def main() -> None:
    """读取命令行题集，用同一份生效语料评分，单独保存各组可复评的排名和对照表。"""
    parser = argparse.ArgumentParser(description="比较混合召回的候选数量，固定本地重排 Top 3")
    parser.add_argument("path", nargs="?", type=Path, default=DATASETS_DIR / "dev-workpilot.json")
    parser.add_argument("--output-dir", type=Path, help="单独保存一组实验，避免覆盖同名实验结果")
    args = parser.parse_args()
    dataset = load_dataset(args.path)
    from evaluation.rag.core.corpus import load_corpus

    corpus = load_corpus()
    runs, times = collect_runs(dataset)
    results = {}
    for n, run in runs.items():
        result = evaluate_run(dataset, run, corpus)
        if result.pending or result.unknown_chunk_ids:
            raise ValueError(f"请先核对缺失证据 {result.pending} 和语料外片段 {result.unknown_chunk_ids}")
        results[n] = result

    output = args.output_dir or OUTPUTS_DIR / f"{args.path.stem}-candidate-sweep"
    output.mkdir(parents=True, exist_ok=True)
    for n, run in runs.items():
        path = output / f"candidates-{n}.json"
        path.write_text(run.model_dump_json(by_alias=True, indent=2), encoding="utf-8")
    table = comparison_table(results, times)
    (output / "comparison.md").write_text(table, encoding="utf-8")
    print(table)
    print(f"结果目录：{output}")


if __name__ == "__main__":
    main()
