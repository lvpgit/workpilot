from unittest import TestCase

from evaluation.evaluate_rag import (
    RagEvaluationCase,
    calculate_rate,
    evaluate_cases,
    matches_expected_heading,
    matches_expected_keywords,
    matches_expected_rewrite,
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
                heading_path="支付失败排查与应急处理手册 > 支付网关日志检查",
                content="检查支付网关日志。",
                score=0.91,
            ),
        ]
        cases = [
            RagEvaluationCase(
                query="支付失败怎么办？",
                caseType="procedure",
                shouldRetrieve=True,
                expectedDocuments=["支付失败排查与应急处理手册.md"],
                expectedHeadingPaths=["支付失败排查与应急处理手册 > 支付网关日志检查"],
                expectedHeadingTerms=["支付网关日志检查"],
                expectedKeywords=["支付网关", "日志"],
            ),
            RagEvaluationCase(
                query="现在北京几点？",
                caseType="tool_route",
                shouldRetrieve=False,
            ),
        ]

        summary, results = evaluate_cases(
            cases,
            route_decider=lambda query, _: (not query.startswith("现在"), "测试路由"),
            query_rewriter=lambda query, _: query,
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
        self.assertEqual(1.0, summary["rawExpectedHeadingHitRate"])
        self.assertEqual(1.0, summary["finalExpectedHeadingHitRate"])
        self.assertEqual(1.0, summary["rawExpectedKeywordsHitRate"])
        self.assertEqual(1.0, summary["finalExpectedKeywordsHitRate"])
        self.assertEqual({"procedure": 1, "tool_route": 1}, summary["caseTypeCounts"])
        self.assertEqual(0, summary["falseRetrievalCases"])
        self.assertEqual("procedure", results[0].case_type)
        self.assertEqual(["支付网关日志检查"], results[0].expected_heading_terms)
        self.assertTrue(results[0].raw_expected_heading_hit)
        self.assertTrue(results[0].final_expected_keywords_hit)
        self.assertEqual(
            "支付失败排查与应急处理手册 > 支付网关日志检查",
            results[0].raw_hits[0]["headingPath"],
        )
        self.assertEqual("检查支付网关日志。", results[0].raw_hits[0]["preview"])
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
            route_decider=lambda *_: (True, "测试路由"),
            query_rewriter=lambda query, _: query,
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

    def test_evaluate_cases_uses_rewritten_query_for_retrieval(self):
        requested_queries = []
        cases = [
            RagEvaluationCase(
                query="最长可以申请几天？",
                history=[{
                    "userMessage": "临时权限怎么申请？",
                    "assistantAnswer": "请在权限平台提交申请。",
                }],
                shouldRetrieve=True,
                expectedRewrittenQuery="临时权限最长可以申请几天？",
            ),
        ]

        summary, results = evaluate_cases(
            cases,
            route_decider=lambda *_: (True, "测试路由"),
            query_rewriter=lambda *_: "临时权限最长可以申请几天？",
            retriever=lambda query: requested_queries.append(query) or RagRetrievalResult(
                raw_results=[],
                filtered_results=[],
                final_results=[],
            ),
        )

        self.assertEqual(["临时权限最长可以申请几天？"], requested_queries)
        self.assertEqual("临时权限最长可以申请几天？", results[0].retrieval_query)
        self.assertTrue(results[0].rewritten_query_matches_expected)
        self.assertEqual(1.0, summary["queryRewriteAccuracy"])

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

    def test_matches_expected_heading_supports_heading_path_and_section_title(self):
        contexts = [
            KnowledgeContextItem(
                heading_path="企业账号登录与权限申请指南 > 权限申请",
                section_title="权限申请",
                content="临时权限最长可以申请 30 天。",
            ),
        ]

        self.assertTrue(matches_expected_heading(
            contexts,
            ["企业账号登录与权限申请指南 > 权限申请"],
        ))
        self.assertTrue(matches_expected_heading(
            contexts,
            ["权限申请"],
        ))

    def test_matches_expected_keywords_requires_all_keywords(self):
        contexts = [
            KnowledgeContextItem(
                heading_path="企业账号登录与权限申请指南 > 权限申请",
                content="临时权限最长可以申请 30 天。",
            ),
        ]

        self.assertTrue(matches_expected_keywords(
            contexts,
            ["临时权限", "30 天"],
        ))
        self.assertFalse(matches_expected_keywords(
            contexts,
            ["临时权限", "系统负责人"],
        ))

    def test_matches_expected_rewrite_uses_semantic_terms(self):
        self.assertTrue(matches_expected_rewrite(
            "临时权限最长可以申请几天？",
            "临时权限最长可以申请多少天？",
            ["临时权限", "最长", "申请", "天"],
        ))

    def test_calculate_rate_returns_zero_when_denominator_is_zero(self):
        self.assertEqual(0.0, calculate_rate(0, 0))
