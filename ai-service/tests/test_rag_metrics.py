"""验证离线检索指标的截断位置、相关性判断与分母。"""

from unittest import TestCase

from evaluation.rag.retrieval.metrics import (
    evidence_coverage_at_k,
    hit_at_k,
    hit_rate_at_k,
    mean_at_k,
    mrr_at_k,
    ndcg_at_k,
    precision_at_k,
    recall_at_k,
    reciprocal_rank_at_k,
)


class HitRateTest(TestCase):
    """确保单题只计一次命中，整组只统计有正例标注的题目。"""

    def test_cutoff(self):
        """第一个正例恰好在第二位，显式标为无关的第一位不算命中。"""
        relevance = {"178": 0, "175": 1, "172": 1}
        ranking = [178, "175", 172]
        self.assertEqual(hit_at_k(relevance, ranking, 1), 0)
        self.assertEqual(hit_at_k(relevance, ranking, 2), 1)
        self.assertEqual(hit_at_k(relevance, ranking, 3), 1)

    def test_denominator(self):
        """空排名和缺失排名都按未命中计入分母，额外的闲聊题不计入。"""
        qrels = {"a": {"1": 1}, "b": {"2": 1}, "c": {"3": 1}}
        rankings = {"a": [1], "b": [], "greeting": [1]}
        self.assertEqual(hit_rate_at_k(qrels, rankings, 3), 1 / 3)

    def test_invalid_inputs(self):
        """拒绝无效的截断深度、缺少正例和空评测集，避免产生误导性分数。"""
        with self.assertRaises(ValueError):
            hit_at_k({"1": 1}, [1], 0)
        with self.assertRaises(ValueError):
            hit_at_k({"1": 0}, [1], 1)
        with self.assertRaises(ValueError):
            hit_rate_at_k({}, {}, 1)


class PrecisionRecallTest(TestCase):
    """验证查准率与查全率的分母、重复片段和跨题汇总口径。"""

    def test_different_denominators(self):
        """前三个片段只命中两个正例之一，Precision 为 1/3，Recall 为 1/2。"""
        relevance = {"172": 1, "179": 1, "175": 0}
        ranking = [172, 175, 180, 179]
        self.assertEqual(precision_at_k(relevance, ranking, 3), 1 / 3)
        self.assertEqual(recall_at_k(relevance, ranking, 3), 1 / 2)

    def test_duplicates_and_short_ranking(self):
        """相同 ID 的整数与字符串只占一个名次，空位不改变 Precision 的分母。"""
        relevance = {"1": 1, "2": 1}
        ranking = [1, "1", 2]
        self.assertEqual(recall_at_k(relevance, ranking, 2), 1)
        self.assertEqual(precision_at_k(relevance, ranking, 3), 2 / 3)
        self.assertEqual(hit_at_k({"2": 1}, ranking, 2), 1)

    def test_macro_average(self):
        """正例数量不同的题目等权平均，缺少排名的题得零分。"""
        qrels = {"a": {"1": 1}, "b": {"2": 1, "3": 1}, "c": {"4": 1}}
        rankings = {"a": [1], "b": [2]}
        self.assertEqual(mean_at_k(precision_at_k, qrels, rankings, 2), 1 / 3)
        self.assertEqual(mean_at_k(recall_at_k, qrels, rankings, 2), 0.5)


class EvidenceCoverageTest(TestCase):
    """验证覆盖率按必答要点而非相关片段计分。"""

    def test_alternatives_and_independent_facts(self):
        """相同的两个片段可以是二选一的证据，也可以分别支持两个必要的要点。"""
        alternatives = [{"172", "179"}]
        independent = [{"172"}, {"179"}]
        self.assertEqual(evidence_coverage_at_k(alternatives, [179], 1), 1)
        self.assertEqual(evidence_coverage_at_k(alternatives, [172, 179], 2), 1)
        self.assertEqual(evidence_coverage_at_k(independent, [179], 1), 0.5)
        self.assertEqual(evidence_coverage_at_k(independent, [172, "172", 179], 2), 1)

    def test_shared_chunk_and_cutoff(self):
        """同一片段能同时覆盖两个要点，排在截断位置之后则不计分。"""
        groups = [{"172"}, {"172", "175"}]
        self.assertEqual(evidence_coverage_at_k(groups, [180, 172], 1), 0)
        self.assertEqual(evidence_coverage_at_k(groups, [180, 172], 2), 1)

    def test_macro_average(self):
        """每道题等权，不能将所有题目的要点合并为一个分母，缺失排名按零分计。"""
        groups = {"a": [{"172", "179"}], "b": [{"172"}, {"175"}]}
        rankings = {"a": [172], "b": [172]}
        self.assertEqual(mean_at_k(evidence_coverage_at_k, groups, rankings, 1), 0.75)
        self.assertEqual(mean_at_k(evidence_coverage_at_k, groups, {"a": [172]}, 1), 0.5)

    def test_missing_labels(self):
        """空标注和缺少候选片段的要点不能当成检索未命中。"""
        for groups in ([], [{"172"}, set()]):
            with self.assertRaises(ValueError):
                evidence_coverage_at_k(groups, [172], 1)


class ReciprocalRankTest(TestCase):
    """验证首个正例的位置和未命中题目对平均倒数排名的影响。"""

    def test_same_results_different_order(self):
        """同一组片段只改变顺序，前三名的命中率、查准率和查全率不变，但 RR 会改变。"""
        relevance = {"172": 1}
        first = [172, 175, 180]
        third = [175, 180, 172]
        for metric in (hit_at_k, precision_at_k, recall_at_k):
            self.assertEqual(metric(relevance, first, 3), metric(relevance, third, 3))
        self.assertEqual(reciprocal_rank_at_k(relevance, first, 3), 1)
        self.assertEqual(reciprocal_rank_at_k(relevance, third, 3), 1 / 3)
        self.assertEqual(reciprocal_rank_at_k(relevance, third, 2), 0)

    def test_first_positive_after_deduplication(self):
        """重复片段只占一个名次，后续正例不增加 RR。"""
        relevance = {"178": 0, "175": 1, "172": 1}
        self.assertEqual(reciprocal_rank_at_k(relevance, [178, "178", 175, 172], 3), 1 / 2)

    def test_mean_includes_missing_rankings(self):
        """三题分别排第一、排第二和没有结果，MRR 应为 (1 + 0.5 + 0) / 3。"""
        qrels = {"a": {"1": 1}, "b": {"2": 1}, "c": {"3": 1}}
        rankings = {"a": [1], "b": [1, 2]}
        self.assertEqual(mrr_at_k(qrels, rankings, 2), 0.5)


class NdcgTest(TestCase):
    """验证 nDCG 使用全部正例构造理想排名，并区分位置和相关等级。"""

    def test_later_hits_matter(self):
        """首个正例都排第一时，剩余正例越靠后，nDCG 越低。"""
        relevance = {"172": 1, "175": 1, "179": 1}
        self.assertEqual(ndcg_at_k(relevance, [172, 175, 179, 180, 181], 5), 1)
        self.assertAlmostEqual(ndcg_at_k(relevance, [172, 180, 181, 175, 179], 5), 0.853, places=3)

    def test_ideal_includes_missing_positives(self):
        """两个正例只在第二名命中一个时，分母仍按两个正例排在前两名计算。"""
        relevance = {"1": 1, "2": 1}
        self.assertAlmostEqual(ndcg_at_k(relevance, [3, 1, 4], 3), 0.386853, places=6)
        self.assertEqual(ndcg_at_k(relevance, [], 3), 0)
        self.assertEqual(ndcg_at_k(relevance, [1, "1", 2], 2), 1)

    def test_graded_gain_and_cutoff(self):
        """仅看首位时，等级 1 的收益是理想等级 2 的三分之一。"""
        relevance = {"1": 1, "2": 2}
        self.assertEqual(ndcg_at_k(relevance, [1, 2], 1), 1 / 3)
        self.assertEqual(ndcg_at_k(relevance, [2, 1], 1), 1)
        with self.assertRaises(ValueError):
            ndcg_at_k({"1": 0}, [1], 1)
