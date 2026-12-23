"""比较原话、仅有历史时改写和全部尝试改写的检索效果，不运行路由或回答生成。"""

import argparse
from pathlib import Path
from statistics import mean, median
from time import perf_counter

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import RagCase, RagDataset, load_dataset
from evaluation.rag.experiments import FINAL_K, TOP_K
from evaluation.rag.retrieval.evaluator import EvaluationResult, evaluate_run
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun, chunk_ids


def select_rewrite_cases(dataset: RagDataset, *, followups_only: bool = False) -> RagDataset:
    """选出有标准证据的可回答题；指定 followups_only 时仅保留带历史的问题。"""
    cases = [
        case for case in dataset.cases
        if case.gold.expected_action == "answer" and (not followups_only or case.input.history)
    ]
    if not cases:
        raise ValueError("题集中没有带历史的可回答问题" if followups_only else "题集中没有可回答问题")
    # 单独保存子集，避免复评时将未参与实验的问题当作漏召回。
    keys = {key for case in cases for fact in case.gold.required_facts for key in fact.any_of}
    evidence = {key: value for key, value in dataset.evidence.items() if key in keys}
    return dataset.model_copy(update={"cases": cases, "evidence": evidence})


def _retrieve(case: RagCase, query: str) -> RetrievalRecord:
    """用指定检索词复现消融实验 D 组，返回以原题为标识的候选和重排排名。"""
    from app.rag.embedding_client import embed_sparse_text, embed_text
    from app.rag.reranker import rerank_knowledge_with_model
    from app.rag.vector_store import search_hybrid_chunks

    start = perf_counter()
    candidates = search_hybrid_chunks(embed_text(query), embed_sparse_text(query), TOP_K)
    final = rerank_knowledge_with_model(query, candidates, FINAL_K)
    elapsed = (perf_counter() - start) * 1000
    raw_ids, final_ids = chunk_ids(candidates), chunk_ids(final)
    if len(final_ids) != min(FINAL_K, len(raw_ids)) or len(set(final_ids) & set(raw_ids)) != len(final_ids):
        raise ValueError("重排结果数量不正确，或包含重复、候选集以外的片段")
    return RetrievalRecord(
        case_id=case.id, case_type=case.case_type, query=case.input.question,
        raw_ranking=raw_ids, filtered_ranking=raw_ids, final_ranking=final_ids,
        rerank_fallback=False, latency_ms=round(elapsed, 2),
    )


def collect_runs(dataset: RagDataset) -> tuple[RetrievalRun, RetrievalRun]:
    """逐题改写并检索，返回原话组和改写组。模型异常时停止，不把回退计为未改写。"""
    from app.agent.nodes import rewrite_retrieval_query
    from app.agent.state import add_conversation_turns
    from app.config import config

    if not config.rag_query_rewrite_enabled:
        raise ValueError("请先启用 RAG_QUERY_REWRITE_ENABLED 再运行改写评测")
    original = RetrievalRun(
        split=dataset.split, corpus_version=dataset.corpus_version, collection=config.qdrant_collection,
        top_k=TOP_K, hybrid_enabled=True, rerank_provider="model", rerank_top_n=FINAL_K, results=[],
    )
    rewritten = original.model_copy(deep=True)
    for index, case in enumerate(dataset.cases, 1):
        try:
            # 与线上使用相同的历史轮数上限。模型只接收历史和当前问题，不接收 gold。
            question = case.input.question
            history = add_conversation_turns([], [turn.model_dump() for turn in case.input.history])
            start = perf_counter()
            query = rewrite_retrieval_query(question, history)
            rewrite_ms = round((perf_counter() - start) * 1000, 2)

            # 模型主动保留原话时复用排名，避免重复调用和两次检索的随机差异。
            before = _retrieve(case, question)
            after = before.model_copy() if query == question else _retrieve(case, query)
            after.retrieval_query = query
            after.rewrite_ms = rewrite_ms
            original.results.append(before)
            rewritten.results.append(after)
        except Exception as error:
            raise RuntimeError(f"查询改写实验在 {case.id} 失败：{error}") from error
        print(f"[{index}/{len(dataset.cases)}] {case.id}", flush=True)
    return original, rewritten


def history_only_run(dataset: RagDataset, original: RetrievalRun, rewritten: RetrievalRun) -> RetrievalRun:
    """按题号复用单轮原话和多轮改写排名，模拟只在有历史时调用当前改写模型的策略。"""
    with_history = {case.id for case in dataset.cases if case.input.history}
    by_id = {row.case_id: row for row in rewritten.results}
    rows = [by_id[row.case_id] if row.case_id in with_history else row for row in original.results]
    return original.model_copy(update={"results": rows})


def _group_changes(rewritten: RetrievalRun, before: EvaluationResult, after: EvaluationResult) -> list[str]:
    """按题型对比全部尝试改写与直接检索的最终证据覆盖率，单列提升与退化题数。"""
    lines = [
        "", f"## 全部尝试改写相对原话的证据覆盖率@{FINAL_K}", "",
        "| 题型 | 题数 | 改动原话 | 原话覆盖率 | 改写后覆盖率 | 提升 | 退化 |",
        "|---|---:|---:|---:|---:|---:|---:|",
    ]
    groups: dict[str, list[RetrievalRecord]] = {}
    for row in rewritten.results:
        groups.setdefault(row.case_type, []).append(row)
    for kind, rows in [("全部", rewritten.results), *groups.items()]:
        old, new = (
            [result.stages["final"].by_case[row.case_id]["EvidenceCoverage"] for row in rows]
            for result in (before, after)
        )
        changed = sum(row.query != row.retrieval_query for row in rows)
        gains = sum(right > left for left, right in zip(old, new))
        losses = sum(right < left for left, right in zip(old, new))
        lines.append(
            f"| {kind} | {len(rows)} | {changed} | {mean(old):.1%} | {mean(new):.1%} | {gains} | {losses} |"
        )
    return lines


def comparison_table(
    dataset: RagDataset, runs: dict[str, RetrievalRun], corpus: list[KnowledgeContextItem],
) -> str:
    """用相同语料评分各组排名，返回总体指标、改写成本、分组得失和逐题检索词。"""
    labels = {"original": "原话", "history-only": "仅有历史时改写", "rewritten": "全部尝试改写"}
    history_count = sum(bool(case.input.history) for case in dataset.cases)
    lines = [
        "# 查询改写对照实验", "",
        f"单轮 {len(dataset.cases) - history_count} 题，带历史 {history_count} 题。"
        f"固定混合召回 Top {TOP_K}、本地重排 Top {FINAL_K}。改写开销按所有题平均，未调用计 0。", "",
        f"| 组别 | Recall@{TOP_K} | Hit Rate@{FINAL_K} | MRR@{FINAL_K} | nDCG@{FINAL_K} "
        f"| 证据覆盖率@{FINAL_K} | 证据齐全 | 改写调用数 | 平均改写开销 |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    results = {}
    for name, run in runs.items():
        result = evaluate_run(dataset, run, corpus)
        if result.pending or result.missing_rankings or result.unknown_chunk_ids or result.fallback_cases:
            raise ValueError(f"{labels[name]}组存在缺失证据、缺失排名、语料外片段或重排回退，不能直接比较")
        results[name] = result
        raw, final = result.stages["raw"], result.stages["final"]
        avg = final.averages
        complete = sum(row["EvidenceCoverage"] == 1 for row in final.by_case.values())
        costs = [row.rewrite_ms for row in run.results if row.rewrite_ms is not None]
        lines.append(
            f"| {labels[name]} | {raw.averages['Recall']:.1%} | {avg['HitRate']:.1%} | {avg['MRR']:.3f} "
            f"| {avg['nDCG']:.3f} | {avg['EvidenceCoverage']:.1%} | {complete}/{len(final.by_case)} "
            f"| {len(costs)} | {sum(costs) / len(run.results):.1f} ms |"
        )

    rewritten = runs["rewritten"]
    baseline, experiment = results["original"], results["rewritten"]
    changed = sum(row.query != row.retrieval_query for row in rewritten.results)
    cost = median(row.rewrite_ms for row in rewritten.results if row.rewrite_ms is not None)
    lines.extend(["", f"实际改写 {changed}/{len(dataset.cases)} 题，改写耗时中位数 {cost:.1f} ms。"])
    lines.extend(_group_changes(rewritten, baseline, experiment))
    for row in rewritten.results:
        lines.extend(["", f"## {row.case_id}", "", f"- 原话：{row.query}", f"- 检索词：{row.retrieval_query}"])
        # 分开看召回和重排：证据没进候选，与进了候选却没排到前三，是两个问题。
        for stage, label in [("raw", f"候选@{TOP_K}"), ("final", f"最终@{FINAL_K}")]:
            before, after = (r.stages[stage].by_case[row.case_id]["EvidenceCoverage"] for r in (baseline, experiment))
            lines.append(f"- {label} 证据覆盖率：{before:.1%} → {after:.1%}")
    return "\n".join(lines) + "\n"


def main() -> None:
    """读取专项题集，保存实际参评题目、各组可复评的排名和 Markdown 对照表。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", nargs="?", type=Path, default=DATASETS_DIR / "dev-query-rewrite.json")
    parser.add_argument("--followups-only", action="store_true", help="仅评测有历史的可回答题")
    parser.add_argument("--output-dir", type=Path, help="另存本次实验，避免覆盖以往结果")
    args = parser.parse_args()
    dataset = select_rewrite_cases(load_dataset(args.path), followups_only=args.followups_only)
    from evaluation.rag.core.corpus import load_corpus

    corpus = load_corpus()
    original, rewritten = collect_runs(dataset)
    runs = {"original": original}
    # 只有两类题都存在时，中间组才有独立的比较意义。
    if len({bool(case.input.history) for case in dataset.cases}) == 2:
        runs["history-only"] = history_only_run(dataset, original, rewritten)
    runs["rewritten"] = rewritten
    table = comparison_table(dataset, runs, corpus)
    suffix = "-followups" if args.followups_only else ""
    root = OUTPUTS_DIR / "query-rewrite"
    output = args.output_dir or root / (args.path.stem + suffix)
    output.mkdir(parents=True, exist_ok=True)
    for name, data in {"cases": dataset, **runs}.items():
        (output / f"{name}.json").write_text(data.model_dump_json(by_alias=True, indent=2), encoding="utf-8")
    (output / "comparison.md").write_text(table, encoding="utf-8")
    print(table)
    print(f"结果目录：{output}")


if __name__ == "__main__":
    main()
