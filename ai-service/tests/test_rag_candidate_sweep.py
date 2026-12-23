"""用固定的模拟排名验证候选数量实验，不访问向量库或模型。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.experiments.candidate_sweep import collect_runs, main
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.retrieval.runner import RetrievalRun


class CandidateSweepTest(TestCase):
    """验证各组共享召回、独立重排、评分口径和失败处理。"""

    def setUp(self):
        """为两道退款题准备同一份候选池，第二题所需的另一条证据排在第六。"""
        self.path = DATASETS_DIR / "dev-refund.json"
        self.dataset = load_dataset(self.path)
        self.pool = [KnowledgeContextItem(chunk_id=i, content="干扰项") for i in range(1, 31)]
        for rank, key in [(1, "channel-rule"), (6, "refund-check"), (8, "delay-rule")]:
            evidence = self.dataset.evidence[key]
            self.pool[rank - 1] = KnowledgeContextItem(
                chunk_id=rank, file_name=evidence.document,
                section_title=evidence.section, content=evidence.quote,
            )
        self.pool[0].content += self.dataset.evidence["refund-duration"].quote
        self.dense = self.enterContext(patch("app.rag.embedding_client.embed_text"))
        self.sparse = self.enterContext(patch("app.rag.embedding_client.embed_sparse_text"))
        self.search = self.enterContext(patch("app.rag.vector_store.search_hybrid_chunks", return_value=self.pool))
        self.rerank = self.enterContext(patch("app.rag.reranker.rerank_knowledge_with_model"))

    def test_shared_pool_and_separate_rankings(self):
        """核对原排名前缀、重排输入和按题计算的最终覆盖率，而不是只检查文件存在。"""
        # 每组只能从实际送入的候选里把第六个片段提到第二名。
        self.rerank.side_effect = lambda query, items, top_n: (
            items[:1] + items[5:6] + items[1:3]
        )[:top_n]
        with TemporaryDirectory() as tmp:
            argv = ["sweep", str(self.path), "--output-dir", tmp]
            with patch("sys.argv", argv), patch("evaluation.rag.core.corpus.load_corpus", return_value=self.pool), patch("builtins.print"):
                main()
            for n in (5, 10, 20, 30):
                run = RetrievalRun.model_validate_json((Path(tmp) / f"candidates-{n}.json").read_bytes())
                self.assertEqual((run.top_k, run.rerank_top_n), (n, 3))
                self.assertEqual(run.results[1].raw_ranking, list(range(1, n + 1)))
                self.assertEqual(run.results[1].final_ranking, [1, 2, 3] if n == 5 else [1, 6, 2])
            report = (Path(tmp) / "comparison.md").read_text(encoding="utf-8")
            self.assertIn("N=10，refund-duration-and-check：50.0% → 100.0%", report)
            self.assertIn("75.0% | 1/2", report)
            self.assertIn("100.0% | 2/2", report)

        for mock in (self.dense, self.sparse, self.search):
            self.assertEqual(mock.call_count, 2)
        self.assertTrue(all(call.args[2] == 30 for call in self.search.call_args_list))
        self.assertCountEqual([len(call.args[1]) for call in self.rerank.call_args_list],
                              [3] + [5, 10, 20, 30] * 2)

    def test_invalid_pool_or_reranker_stops_comparison(self):
        """缺少候选或重排异常时带题号退出，不把错误计作零分或回退结果。"""
        self.search.return_value = self.pool[:10]
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*30"):
            collect_runs(self.dataset)
        self.search.return_value = self.pool
        self.rerank.side_effect = [self.pool[:3], self.pool[-3:]]
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*组内片段"):
            collect_runs(self.dataset)
        self.rerank.side_effect = TimeoutError("重排超时")
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*重排超时"):
            collect_runs(self.dataset)
