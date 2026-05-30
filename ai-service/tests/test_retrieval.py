from unittest import TestCase
from unittest.mock import patch

from app.rag.retrieval import retrieve_knowledge
from app.rag.vector_store import to_knowledge_context


class RetrievalTest(TestCase):
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_embeds_query_and_searches_qdrant(self, embed_text, search_similar_chunks):
        search_similar_chunks.return_value = []

        results = retrieve_knowledge(" 支付失败怎么处理？ ", top_k=3)

        self.assertEqual([], results)
        embed_text.assert_called_once_with("支付失败怎么处理？")
        search_similar_chunks.assert_called_once_with([0.1, 0.2], 3)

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
