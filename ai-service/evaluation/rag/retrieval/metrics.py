"""对比标准相关性标注和检索排名，离线计算检索指标。"""

from collections.abc import Callable, Sequence
from math import log2
from statistics import fmean
from typing import TypeVar

Relevance = dict[str, int]
Ranking = Sequence[int | str]
Labels = TypeVar("Labels")  # 单题标注可以是片段相关性，也可以是按要点分组的证据。


def top_k_ids(ranked_ids: Ranking, k: int) -> list[str]:
    """统一片段 ID 为字符串，按首次出现的顺序去重，再截取前 k 个。"""
    if k < 1:
        raise ValueError("k 必须是正整数")
    return list(dict.fromkeys(str(chunk_id) for chunk_id in ranked_ids))[:k]


def _top_k_grades(relevance: Relevance, ranked_ids: Ranking, k: int) -> list[int]:
    """按检索顺序返回前 k 个不同片段的标注等级，未标注或非正等级按 0 计。"""
    top_ids = top_k_ids(ranked_ids, k)
    if not any(grade > 0 for grade in relevance.values()):
        raise ValueError("没有已标注的正例，无法计算检索指标")
    return [max(0, relevance.get(chunk_id, 0)) for chunk_id in top_ids]


def _match_ranks(relevance: Relevance, ranked_ids: Ranking, k: int) -> tuple[list[int], int]:
    """对比单题标注与检索排名，返回前 k 个不同片段中的命中名次列表和全部正例数。"""
    grades = _top_k_grades(relevance, ranked_ids, k)
    # 名次从 1 开始。例如 ranks = [3, 4] 表示共命中 2 条，首次命中在第 3 名。
    ranks = [rank for rank, grade in enumerate(grades, start=1) if grade > 0]
    return ranks, sum(grade > 0 for grade in relevance.values())


def hit_at_k(relevance: Relevance, ranked_ids: Ranking, k: int) -> int:
    """判断单题前 k 个片段是否至少命中一个正例，命中返回 1，否则返回 0。

    relevance 是 qrels[题目 ID]，例如 {"172": 1, "179": 1}。
    ranked_ids 按检索结果从前到后排列，例如 [175, 172] 在 k=1 时未命中，k=2 时命中。
    """
    ranks, _ = _match_ranks(relevance, ranked_ids, k)
    return int(bool(ranks))


def precision_at_k(relevance: Relevance, ranked_ids: Ranking, k: int) -> float:
    """计算单题前 k 个位置中正例所占的比例，返回不足 k 条时空位按未命中计算。"""
    ranks, _ = _match_ranks(relevance, ranked_ids, k)
    return len(ranks) / k


def recall_at_k(relevance: Relevance, ranked_ids: Ranking, k: int) -> float:
    """计算单题全部已标注正例中，有多少比例被检索结果的前 k 个片段覆盖。"""
    ranks, total_relevant = _match_ranks(relevance, ranked_ids, k)
    return len(ranks) / total_relevant


def evidence_coverage_at_k(fact_groups: list[set[str]], ranked_ids: Ranking, k: int) -> float:
    """计算前 k 个片段能支持的必答要点数占全部必答要点数的比例。

    每组代表一个要点，命中组内任意片段就计一次。分母是要点数，不是相关片段数。
    """
    if not fact_groups or not all(fact_groups):
        raise ValueError("缺少必答要点或对应的证据片段，无法计算证据覆盖率")
    top_ids = set(top_k_ids(ranked_ids, k))
    covered = sum(1 for group in fact_groups if group & top_ids)
    return covered / len(fact_groups)


def reciprocal_rank_at_k(relevance: Relevance, ranked_ids: Ranking, k: int) -> float:
    """返回单题前 k 名中首个相关片段的名次倒数（RR@K），未命中则返回 0。

    例如标注正例为 172，检索排名为 [175, 180, 172]，则 RR@2 = 0，RR@3 = 1/3。
    """
    ranks, _ = _match_ranks(relevance, ranked_ids, k)
    return 1 / ranks[0] if ranks else 0.0


def _dcg(grades: list[int]) -> float:
    """对按名次排列的相关等级计算折损累计增益，同一等级排得越靠后，贡献越小。"""
    # 指数收益让等级 0、1、2 分别贡献 0、1、3，再按排名折损。
    return sum((2**grade - 1) / log2(rank + 1) for rank, grade in enumerate(grades, start=1))


def ndcg_at_k(relevance: Relevance, ranked_ids: Ranking, k: int) -> float:
    """返回单题前 k 名的实际 DCG 与理想 DCG 之比，理想排序得 1，完全未命中得 0。

    例如有两个正例，实际前三名等级为 [0, 1, 0]，理想排名为 [1, 1, 0]。
    等级来自人工标注，不是检索器输出的相似度分数。
    """
    actual = _top_k_grades(relevance, ranked_ids, k)
    # 理想排名包含漏召回的正例，末尾收益为 0 的位置可以省略。
    ideal = sorted((grade for grade in relevance.values() if grade > 0), reverse=True)[:k]
    return _dcg(actual) / _dcg(ideal)


def average_scores(rows: list[dict[str, float]]) -> dict[str, float]:
    """对同一阶段的逐题得分等权平均，返回整批或某个题型的六项汇总指标。"""
    if not rows:
        raise ValueError("没有可汇总的逐题得分")
    # 汇总已经算好的分数，不重复检索或评分。只有 Hit 和 RR 汇总后需要改名。
    names = {"Hit": "HitRate", "RR": "MRR"}
    return {names.get(name, name): fmean(row[name] for row in rows) for name in rows[0]}


def mean_at_k(
    metric: Callable[[Labels, Ranking, int], float],
    qrels: dict[str, Labels],
    rankings: dict[str, Ranking],
    k: int,
) -> float:
    """按题号对齐标注和排名，逐题调用传入的指标函数，返回所有题目等权的平均分。"""
    if not qrels:
        raise ValueError("没有可评测的题目，请检查证据映射结果")

    # 分母由标注集决定，不能只统计成功返回结果的题目，否则命中率会虚高。
    total = 0.0
    for case_id, labels in qrels.items():
        total += metric(labels, rankings.get(case_id, []), k)
    return total / len(qrels)


def hit_rate_at_k(qrels: dict[str, Relevance], rankings: dict[str, Ranking], k: int) -> float:
    """对每道题的 Hit@K 取平均，返回至少命中一个正例的题目占比。"""
    return mean_at_k(hit_at_k, qrels, rankings, k)


def mrr_at_k(qrels: dict[str, Relevance], rankings: dict[str, Ranking], k: int) -> float:
    """按题号对齐标注与检索排名，返回所有题目 RR@K 的平均值，未命中的题也计入分母。"""
    return mean_at_k(reciprocal_rank_at_k, qrels, rankings, k)


if __name__ == "__main__":
    from evaluation import DATASETS_DIR
    from evaluation.rag.core.dataset import load_dataset
    from evaluation.rag.core.evidence_mapper import build_fact_groups, build_qrels

    # 读取退款题的真实标注，固定示例片段编号，不依赖本机数据库。
    dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
    evidence_chunks = {
        "channel-rule": [172], "delay-rule": [179],
        "refund-duration": [172], "refund-check": [175],
    }
    qrels, _ = build_qrels(dataset, evidence_chunks)
    #  构造检索结果
    rankings = {
        "refund-promise": [172, 175, 180],
        "refund-duration-and-check": [178, 175, 176],
    }
    print("退款示例（模拟排名）")
    for k in (1, 2, 3):
        print(
            f"Hit Rate@{k} = {hit_rate_at_k(qrels, rankings, k):.1%}  "
            f"Precision@{k} = {mean_at_k(precision_at_k, qrels, rankings, k):.1%}  "
            f"Recall@{k} = {mean_at_k(recall_at_k, qrels, rankings, k):.1%}  "
            f"MRR@{k} = {mrr_at_k(qrels, rankings, k):.3f}  "
            f"nDCG@{k} = {mean_at_k(ndcg_at_k, qrels, rankings, k):.3f}"
        )

    print("首条命中相同，后续相关片段排名不同（模拟排名）")
    relevance = {"172": 1, "175": 1, "179": 1}
    for ranking in ([172, 175, 179, 180, 181], [172, 180, 181, 175, 179]):
        print(f"{ranking}  RR@5 = {reciprocal_rank_at_k(relevance, ranking, 5):.3f}  "
              f"nDCG@5 = {ndcg_at_k(relevance, ranking, 5):.3f}")

    print("两题都只召回片段 172（模拟排名）")
    groups, _ = build_fact_groups(dataset, evidence_chunks)
    same_rankings = {case_id: [172] for case_id in groups}
    for case_id, facts in groups.items():
        ranking = same_rankings[case_id]
        print(f"{case_id}  Recall@1 = {recall_at_k(qrels[case_id], ranking, 1):.1%}  "
              f"Evidence Coverage@1 = {evidence_coverage_at_k(facts, ranking, 1):.1%}")
    print(f"平均证据覆盖率@1 = {mean_at_k(evidence_coverage_at_k, groups, same_rankings, 1):.1%}")
