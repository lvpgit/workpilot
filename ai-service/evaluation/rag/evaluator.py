"""将保存的检索排名与当前语料中的标准证据对齐，计算各阶段逐题得分和宏平均。"""

import argparse
from dataclasses import dataclass
from pathlib import Path

from app.schemas import KnowledgeContextItem
from evaluation.rag import metrics
from evaluation.rag.dataset import DEFAULT_DATASET, RagDataset, load_dataset
from evaluation.rag.evidence_mapper import (
    FactGroups, Qrels, build_fact_groups, find_chunk_ids, qrels_from_groups,
)
from evaluation.rag.retrieval_runner import RetrievalRun


@dataclass
class StageScores:
    """记录一个检索阶段的截断位置、逐题指标和按题等权的平均值。"""

    k: int
    by_case: dict[str, dict[str, float]]
    averages: dict[str, float]


@dataclass
class EvaluationResult:
    """保存三个阶段的得分和需要复核的记录，供终端查看或后续生成报告。"""

    stages: dict[str, StageScores]
    fact_groups: FactGroups
    pending: dict[str, list[str]]
    missing_rankings: list[str]
    fallback_cases: list[str]
    unknown_chunk_ids: list[int]


def _check_run(dataset: RagDataset, run: RetrievalRun) -> None:
    """核对题集与采集文件的版本和题目身份，防止把不同实验的排名当成同一批题评分。"""
    if (run.split, run.corpus_version) != (dataset.split, dataset.corpus_version):
        raise ValueError("采集文件的 split 或 corpusVersion 与评测集不一致")

    cases = {case.id: case for case in dataset.cases}
    seen = set()
    for row in run.results:
        if row.case_id in seen:
            raise ValueError(f"采集文件中题号重复：{row.case_id}")
        seen.add(row.case_id)
        case = cases.get(row.case_id)
        if not case or row.query != case.input.question or row.case_type != case.case_type:
            raise ValueError(f"采集记录与评测集的题号、问题或题型不一致：{row.case_id}")


def _score_stage(
    qrels: Qrels, groups: FactGroups, rankings: dict[str, list[int]], k: int
) -> StageScores:
    """用同一批标准片段和要点分组评估一个阶段的前 k 名，返回单题分数与宏平均。"""
    by_case = {}
    # 按标准答案遍历，而不是按采集结果遍历，缺失排名的可评题也计入分母。
    for case_id, relevance in qrels.items():
        ranking = rankings.get(case_id, [])
        by_case[case_id] = {
            "Hit": metrics.hit_at_k(relevance, ranking, k),
            "Precision": metrics.precision_at_k(relevance, ranking, k),
            "Recall": metrics.recall_at_k(relevance, ranking, k),
            "RR": metrics.reciprocal_rank_at_k(relevance, ranking, k),
            "nDCG": metrics.ndcg_at_k(relevance, ranking, k),
            "EvidenceCoverage": metrics.evidence_coverage_at_k(groups[case_id], ranking, k),
        }

    return StageScores(k, by_case, metrics.average_scores(list(by_case.values())))


def evaluate_run(
    dataset: RagDataset, run: RetrievalRun, corpus: list[KnowledgeContextItem], k: int | None = None
) -> EvaluationResult:
    """对照题集和生效语料评价已保存的排名；指定 k 时三个阶段统一截断，否则按采集上限评分。"""
    _check_run(dataset, run)
    final_limit = run.top_k
    if run.rerank_provider is not None:
        if run.rerank_top_n is None:
            raise ValueError("采集文件开启了重排，但缺少 rerankTopN")
        final_limit = min(run.top_k, run.rerank_top_n)
    if final_limit < 1:
        raise ValueError("采集文件中的召回和重排上限必须为正整数")
    if k is not None and not 1 <= k <= final_limit:
        raise ValueError(f"统一评分的 k 必须在 1 到 {final_limit} 之间")

    # 从完整语料定位证据一次，所有阶段共用相同的可评题和正例。
    evidence_chunks = {key: find_chunk_ids(evidence, corpus) for key, evidence in dataset.evidence.items()}
    groups, pending = build_fact_groups(dataset, evidence_chunks)
    qrels = qrels_from_groups(groups)
    if not qrels:
        raise ValueError(f"没有可评分的 answer 题，请检查评测集及待复核证据：{pending}")

    # 保留采集时的顺序和位置。当前语料查不到的片段必须提示，不能删除后让其他片段前移。
    rankings = {
        "raw": {row.case_id: row.raw_ranking for row in run.results},
        "filtered": {row.case_id: row.filtered_ranking for row in run.results},
        "final": {row.case_id: row.final_ranking for row in run.results},
    }
    stages = {}
    ranked_ids = set()
    for stage, rows in rankings.items():
        limit = final_limit if stage == "final" else run.top_k
        stages[stage] = _score_stage(qrels, groups, rows, k if k is not None else limit)
        for case_id in qrels:
            ranked_ids.update(rows.get(case_id, []))

    return EvaluationResult(
        stages=stages,
        fact_groups=groups,
        pending=pending,
        missing_rankings=sorted(qrels.keys() - rankings["raw"].keys()),
        fallback_cases=[row.case_id for row in run.results if row.case_id in qrels and row.rerank_fallback],
        unknown_chunk_ids=sorted(ranked_ids - {item.chunk_id for item in corpus}),
    )


def main() -> None:
    """按命令行指定的题集、排名文件和 K 打印得分，指定 --report 时同步保存评测报告。"""
    root = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description="评估已保存的检索排名，不重新执行检索")
    parser.add_argument("path", type=Path, nargs="?", default=DEFAULT_DATASET, help="评测集 JSON")
    parser.add_argument("--run", type=Path, help="采集文件，默认读取 outputs 下对应的排名 JSON")
    parser.add_argument("--k", type=int, help="统一比较三个阶段的前 K 名，默认按各阶段上限计算")
    parser.add_argument("--report", action="store_true", help="在 outputs 目录生成 Markdown 和 JSON 报告")
    args = parser.parse_args()
    path = args.run or root / "outputs" / f"{args.path.stem}-retrieval.json"
    if not path.is_file():
        parser.error(f"未找到采集文件 {path}，请先运行 retrieval_runner 或通过 --run 指定文件")

    from evaluation.rag.corpus import load_corpus

    try:
        dataset = load_dataset(args.path)
        run = RetrievalRun.model_validate_json(path.read_text(encoding="utf-8"))
        result = evaluate_run(dataset, run, load_corpus(), args.k)
    except (OSError, ValueError) as error:
        parser.error(str(error))

    print(f"题集 {dataset.corpus_version}：共 {len(dataset.cases)} 题，"
          f"可评 {len(result.stages['raw'].by_case)} 题，待复核 {len(result.pending)} 题")
    for label, items in [
        ("待复核证据", result.pending),
        ("缺失排名，按零分计", result.missing_rankings),
        ("重排回退，按实际结果计分", result.fallback_cases),
        ("当前语料未找到以下片段，保留原排名，请核对索引版本", result.unknown_chunk_ids),
    ]:
        if items:
            print(f"{label}：{items}")
    for stage, scores in result.stages.items():
        print(f"\n{stage}@{scores.k}")
        for name, values in [*scores.by_case.items(), ("宏平均", scores.averages)]:
            print(name, "  ".join(f"{key}={value:.3f}" for key, value in values.items()))

    if args.report:
        from evaluation.rag.reporter import write_report

        # 报告复用本次评分的证据和排名，不再次读取数据库。
        markdown, data = write_report(dataset, run, result, path, root / "outputs")
        print(f"\n评测报告：{markdown}\n结构化结果：{data}")


if __name__ == "__main__":
    main()
