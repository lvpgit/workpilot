from collections import Counter
from unittest import TestCase
from unittest.mock import patch

from app.rag.retrieval import (
    filter_by_score_threshold,
    fuse_hybrid_results,
    retrieve_knowledge,
    retrieve_knowledge_details,
)
from app.rag.reranker import build_model_rerank_passage, rerank_knowledge_with_model
from app.rag.lexical_search import score_bm25, tokenize
from app.rag.vector_store import to_knowledge_context
from app.schemas import KnowledgeContextItem, SparseEmbeddingVector


class RetrievalTest(TestCase):
    @patch("app.rag.retrieval.config.rag_rerank_enabled", False)
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_embeds_query_and_searches_qdrant(self, embed_text, search_similar_chunks):
        search_similar_chunks.return_value = []

        results = retrieve_knowledge(" 支付失败怎么处理？ ", top_k=3)

        self.assertEqual([], results)
        embed_text.assert_called_once_with("支付失败怎么处理？")
        search_similar_chunks.assert_called_once_with([0.1, 0.2], 3)

    @patch("app.rag.retrieval.config.rag_rerank_enabled", False)
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_filters_low_score_results(self, _, search_similar_chunks):
        search_similar_chunks.return_value = [
            KnowledgeContextItem(content="高相关片段", score=0.91),
            KnowledgeContextItem(content="低相关片段", score=0.12),
        ]

        results = retrieve_knowledge("支付失败怎么处理？")

        self.assertEqual(["高相关片段"], [item.content for item in results])

    @patch("app.rag.retrieval.config.rag_rerank_enabled", False)
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_details_returns_raw_and_filtered_results(self, _, search_similar_chunks):
        search_similar_chunks.return_value = [
            KnowledgeContextItem(content="高相关片段", score=0.91),
            KnowledgeContextItem(content="低相关片段", score=0.12),
        ]

        result = retrieve_knowledge_details("支付失败怎么处理？")

        self.assertEqual(2, len(result.raw_results))
        self.assertEqual(["高相关片段"], [
            item.content for item in result.filtered_results
        ])
        self.assertEqual(result.filtered_results, result.final_results)
        self.assertFalse(result.rerank_fallback)

    @patch("app.rag.retrieval.rerank_knowledge")
    @patch("app.rag.retrieval.config.rag_rerank_provider", "llm")
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_uses_reranked_results(self, _, search_similar_chunks, rerank_knowledge):
        raw_results = [
            KnowledgeContextItem(content="向量分数较高", score=0.8),
            KnowledgeContextItem(content="精排后更相关", score=0.4),
        ]
        rerank_knowledge.return_value = [
            raw_results[1].model_copy(update={"rerank_score": 0.95}),
        ]
        search_similar_chunks.return_value = raw_results

        result = retrieve_knowledge("支付失败怎么处理？")

        rerank_knowledge.assert_called_once()
        self.assertEqual(["精排后更相关"], [item.content for item in result])

    @patch("app.rag.retrieval.rerank_knowledge_with_model")
    @patch("app.rag.retrieval.config.rag_rerank_provider", "model")
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_uses_model_reranker_when_configured(
        self,
        _,
        search_similar_chunks,
        rerank_knowledge_with_model_mock,
    ):
        raw_results = [
            KnowledgeContextItem(content="普通候选", score=0.8),
            KnowledgeContextItem(content="模型精排候选", score=0.4),
        ]
        rerank_knowledge_with_model_mock.return_value = [
            raw_results[1].model_copy(update={"rerank_score": 0.93}),
        ]
        search_similar_chunks.return_value = raw_results

        result = retrieve_knowledge("支付失败怎么处理？")

        rerank_knowledge_with_model_mock.assert_called_once()
        self.assertEqual(["模型精排候选"], [item.content for item in result])

    @patch("app.rag.retrieval.rerank_knowledge", side_effect=RuntimeError("模拟重排序异常"))
    @patch("app.rag.retrieval.config.rag_rerank_provider", "llm")
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", False)
    @patch("app.rag.retrieval.search_similar_chunks")
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_falls_back_when_rerank_fails(self, _, search_similar_chunks, __):
        """重排异常时使用过滤后的片段，同时让采集程序能识别这次回退。"""
        search_similar_chunks.return_value = [
            KnowledgeContextItem(content="高相关片段", score=0.91),
            KnowledgeContextItem(content="低相关片段", score=0.12),
        ]

        result = retrieve_knowledge_details("支付失败怎么处理？")

        self.assertEqual(["高相关片段"], [item.content for item in result.final_results])
        self.assertTrue(result.rerank_fallback)

    @patch("app.rag.retrieval.config.rag_rerank_enabled", False)
    @patch("app.rag.retrieval.config.rag_hybrid_enabled", True)
    @patch("app.rag.retrieval.search_hybrid_chunks")
    @patch("app.rag.retrieval.embed_sparse_text", return_value=SparseEmbeddingVector(indices=[1], values=[1.0]))
    @patch("app.rag.retrieval.embed_text", return_value=[0.1, 0.2])
    def test_retrieve_knowledge_uses_hybrid_results(self, _, embed_sparse_text, search_hybrid_chunks):
        hybrid_results = [
            KnowledgeContextItem(chunk_id=1, content="混合命中", hybrid_score=0.5, retrieval_source="qdrant_hybrid"),
        ]
        search_hybrid_chunks.return_value = hybrid_results

        result = retrieve_knowledge_details("二级故障同步进度", top_k=2)

        embed_sparse_text.assert_called_once_with("二级故障同步进度")
        search_hybrid_chunks.assert_called_once()
        self.assertEqual(["混合命中"], [item.content for item in result.raw_results])
        self.assertEqual(result.raw_results, result.filtered_results)
        self.assertTrue(all(item.hybrid_score is not None for item in result.raw_results))

    def test_fuse_hybrid_results_deduplicates_and_marks_sources(self):
        shared_vector = KnowledgeContextItem(chunk_id=1, content="重复扣款", score=0.8)
        shared_keyword = KnowledgeContextItem(chunk_id=1, content="重复扣款", lexical_score=4.2)
        keyword_only = KnowledgeContextItem(chunk_id=2, content="支付超时", lexical_score=3.1)

        result = fuse_hybrid_results(
            [shared_vector],
            [shared_keyword, keyword_only],
            limit=3,
            rrf_k=60,
        )

        self.assertEqual([1, 2], [item.chunk_id for item in result])
        self.assertEqual("vector+keyword", result[0].retrieval_source)
        self.assertEqual(4.2, result[0].lexical_score)
        self.assertGreater(result[0].hybrid_score, result[1].hybrid_score)

    def test_score_bm25_ranks_keyword_matched_chunk_first(self):
        query_terms = tokenize("重复扣款怎么处理")
        matched = KnowledgeContextItem(chunk_id=1, content="重复扣款需要先核对支付流水。")
        unrelated = KnowledgeContextItem(chunk_id=2, content="员工登录工作台需要验证码。")
        documents = (
            (matched, Counter(tokenize(matched.content)), len(tokenize(matched.content))),
            (unrelated, Counter(tokenize(unrelated.content)), len(tokenize(unrelated.content))),
        )

        result = score_bm25(query_terms, documents)

        self.assertEqual(1, result[0][0].chunk_id)
        self.assertGreater(result[0][1], 0)

    def test_to_knowledge_context_maps_qdrant_payload(self):
        result = to_knowledge_context({
            "documentId": 1,
            "chunkId": 2,
            "chunkIndex": 0,
            "chunkType": "SECTION",
            "sectionTitle": "支付失败排查",
            "headingPath": "支付处理 > 支付失败排查",
            "content": "检查支付网关日志。",
            "charCount": 9,
            "startOffset": 12,
            "endOffset": 21,
            "prevChunkIndex": None,
            "nextChunkIndex": 1,
        }, 0.91)

        self.assertEqual(1, result.document_id)
        self.assertEqual(2, result.chunk_id)
        self.assertEqual("SECTION", result.chunk_type)
        self.assertEqual("支付失败排查", result.section_title)
        self.assertEqual("支付处理 > 支付失败排查", result.heading_path)
        self.assertEqual("检查支付网关日志。", result.content)
        self.assertEqual(12, result.start_offset)
        self.assertEqual(21, result.end_offset)
        self.assertIsNone(result.prev_chunk_index)
        self.assertEqual(1, result.next_chunk_index)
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

    @patch("app.rag.reranker.compute_model_rerank_scores", return_value=[0.001, 0.91, 0.02])
    def test_rerank_knowledge_with_model_sorts_and_returns_top_n_candidates(self, compute_scores):
        candidates = [
            KnowledgeContextItem(content="低相关", document_title="文档 A"),
            KnowledgeContextItem(content="最高相关", document_title="文档 B"),
            KnowledgeContextItem(content="中等相关", document_title="文档 C"),
        ]

        result = rerank_knowledge_with_model(
            "怎么处理支付失败？",
            candidates,
            top_n=2,
            score_threshold=0.5,
        )

        compute_scores.assert_called_once()
        self.assertEqual(["最高相关", "中等相关"], [item.content for item in result])
        self.assertEqual([0.91, 0.02], [item.rerank_score for item in result])

    @patch("app.rag.reranker.config.rag_rerank_passage_max_chars", 40)
    def test_build_model_rerank_passage_includes_metadata_and_truncates_content(self):
        item = KnowledgeContextItem(
            document_title="支付失败手册",
            file_name="pay.md",
            heading_path="支付失败手册 > 重复扣款",
            section_title="重复扣款",
            content="收到重复扣款反馈后，应先核对订单号和支付流水。",
        )

        passage = build_model_rerank_passage(item)

        self.assertIn("文档标题：支付失败手册", passage)
        self.assertLessEqual(len(passage), 40)
