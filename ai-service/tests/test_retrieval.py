from unittest import TestCase
from unittest.mock import patch

from app.rag.retrieval import filter_by_score_threshold, retrieve_knowledge
from app.rag.vector_store import to_knowledge_context
from app.schemas import KnowledgeContextItem


class RetrievalTest(TestCase):
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_embeds_query_and_searches_qdrant(self, embed_text, search_similar_chunks):
        search_similar_chunks.return_value = []

        results = retrieve_knowledge(" 支付失败怎么处理？ ", top_k=3)

        self.assertEqual([], results)
        embed_text.assert_called_once_with("支付失败怎么处理？")
        search_similar_chunks.assert_called_once_with([0.1, 0.2], 3)

    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_filters_low_score_results(self, _, search_similar_chunks):
        search_similar_chunks.return_value = [
            KnowledgeContextItem(content="高相关片段", score=0.91),
            KnowledgeContextItem(content="低相关片段", score=0.12),
        ]

        results = retrieve_knowledge("支付失败怎么处理？")

        self.assertEqual(["高相关片段"], [item.content for item in results])

    def test_to_knowledge_context_maps_qdrant_payload(self):
        result = to_knowledge_context({
            "documentId": 1,
            "chunkId": 2,
            "chunkIndex": 0,
            "content": "检查支付网关日志。",
            "charCount": 9,
        }, 0.91)

        self.assertEqual(1, result.document_id)
        self.assertEqual(2, result.chunk_id)
        self.assertEqual("检查支付网关日志。", result.content)
        self.assertEqual(0.91, result.score)

    def test_filter_by_score_threshold_keeps_relevant_results(self):
        results = [
            KnowledgeContextItem(content="高相关片段", score=0.91),
            KnowledgeContextItem(content="边界片段", score=0.65),
            KnowledgeContextItem(content="低相关片段", score=0.64),
            KnowledgeContextItem(content="无分数片段", score=None),
        ]

        filtered_results = filter_by_score_threshold(results, 0.65)

        self.assertEqual(["高相关片段", "边界片段"], [
            item.content for item in filtered_results
        ])

    def test_filter_by_score_threshold_rejects_invalid_threshold(self):
        with self.assertRaisesRegex(ValueError, "相似度阈值必须在 0 到 1 之间"):
            filter_by_score_threshold([], 1.01)
