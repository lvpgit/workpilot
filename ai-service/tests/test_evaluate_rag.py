from unittest import TestCase

from evaluation.evaluate_rag import (
    RagEvaluationCase,
    calculate_rate,
    evaluate_cases,
    matches_expected_document,
)
from app.rag.retrieval import RagRetrievalResult
from app.schemas import KnowledgeContextItem


class EvaluateRagTest(TestCase):
    """功能描述：验证 RAG 离线评估指标计算逻辑。"""

    def test_evaluate_cases_summarizes_route_and_document_metrics(self):
        contexts = [
            KnowledgeContextItem(
                file_name="支付失败排查与应急处理手册.md",
                content="检查支付网关日志。",
                score=0.91,
            ),
        ]
        cases = [
            RagEvaluationCase(
                query="支付失败怎么办？",
                shouldRetrieve=True,
                expectedDocuments=["支付失败排查与应急处理手册.md"],
            ),
            RagEvaluationCase(
                query="现在北京几点？",
                shouldRetrieve=False,
            ),
        ]

        summary, results = evaluate_cases(
            cases,
            route_decider=lambda query: (not query.startswith("现在"), "测试路由"),
            retriever=lambda _: RagRetrievalResult(
                raw_results=contexts,
                filtered_results=contexts,
                final_results=contexts,
            ),
        )

        self.assertEqual(1.0, summary["routeAccuracy"])
        self.assertEqual(1.0, summary["rawExpectedDocumentHitRate"])
        self.assertEqual(1.0, summary["filteredExpectedDocumentHitRate"])
        self.assertEqual(1.0, summary["finalExpectedDocumentHitRate"])
        self.assertEqual(0, summary["falseRetrievalCases"])
        self.assertEqual([], results[1].raw_hits)
        self.assertEqual([], results[1].filtered_hits)
        self.assertEqual([], results[1].final_hits)

    def test_evaluate_cases_counts_results_removed_by_threshold(self):
        raw_contexts = [
            KnowledgeContextItem(
                file_name="企业账号登录与权限申请指南.md",
                content="临时权限最长不超过三十天。",
                score=0.49,
            ),
        ]
        cases = [
            RagEvaluationCase(
                query="临时权限最长可以申请多少天？",
                shouldRetrieve=True,
                expectedDocuments=["企业账号登录与权限申请指南.md"],
            ),
        ]

        summary, results = evaluate_cases(
            cases,
            route_decider=lambda _: (True, "测试路由"),
            retriever=lambda _: RagRetrievalResult(
                raw_results=raw_contexts,
                filtered_results=[],
                final_results=raw_contexts,
            ),
        )

        self.assertEqual(1, summary["filteredOutAllResultCases"])
        self.assertEqual(1.0, summary["rawExpectedDocumentHitRate"])
        self.assertEqual(0.0, summary["filteredExpectedDocumentHitRate"])
        self.assertEqual(1.0, summary["finalExpectedDocumentHitRate"])
        self.assertEqual([], results[0].filtered_hits)

    def test_matches_expected_document_supports_document_title(self):
        contexts = [
            KnowledgeContextItem(
                document_title="订单退款与售后处理规范.md",
                content="退款审核流程。",
            ),
        ]

        self.assertTrue(matches_expected_document(
            contexts,
            ["订单退款与售后处理规范.md"],
        ))

    def test_calculate_rate_returns_zero_when_denominator_is_zero(self):
        self.assertEqual(0.0, calculate_rate(0, 0))
