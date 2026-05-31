from unittest import TestCase
from unittest.mock import Mock, patch

from app.rag.reranker import build_rerank_prompt, rerank_knowledge
from app.schemas import KnowledgeContextItem


class RerankerTest(TestCase):
    """功能描述：验证 RAG 重排序评分、过滤和排序逻辑。"""

    @patch("app.rag.reranker.get_llm_model")
    def test_rerank_knowledge_sorts_and_filters_candidates(self, get_llm_model):
        rerank_llm = Mock()
        rerank_llm.invoke.return_value = Mock(items=[
            Mock(index=0, score=0.4),
            Mock(index=1, score=0.95),
            Mock(index=2, score=0.75),
        ])
        get_llm_model.return_value.with_structured_output.return_value = rerank_llm
        candidates = [
            KnowledgeContextItem(content="无关片段", score=0.8),
            KnowledgeContextItem(content="最相关片段", score=0.4),
            KnowledgeContextItem(content="次相关片段", score=0.6),
        ]

        results = rerank_knowledge(
            "支付失败怎么处理？",
            candidates,
            top_n=2,
            score_threshold=0.5,
        )

        self.assertEqual(["最相关片段", "次相关片段"], [
            item.content for item in results
        ])
        self.assertEqual([0.95, 0.75], [
            item.rerank_score for item in results
        ])

    def test_rerank_knowledge_rejects_empty_query(self):
        with self.assertRaisesRegex(ValueError, "重排序问题不能为空"):
            rerank_knowledge(" ", [])

    def test_build_rerank_prompt_contains_candidate_content(self):
        result = build_rerank_prompt(
            "支付失败怎么办？",
            [KnowledgeContextItem(content="检查支付网关日志。")],
        )

        self.assertIn("支付失败怎么办？", result)
        self.assertIn("检查支付网关日志。", result)
