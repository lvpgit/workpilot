"""用内存 Qdrant 和固定向量验证消融实验，不调用外部模型。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from qdrant_client import QdrantClient, models

from app.config import config
from app.rag.vector_store import search_sparse_chunks
from app.schemas import KnowledgeContextItem, SparseEmbeddingVector
from evaluation import DATASETS_DIR
from evaluation.rag.experiments.ablation import collect_runs, main
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.retrieval.evaluator import evaluate_run
from evaluation.rag.retrieval.reporter import build_report, render_markdown
from evaluation.rag.retrieval.runner import RetrievalRun


class AblationTest(TestCase):
    """检查版本过滤、四组输入是否一致、统一截断和旧报告兼容性。"""

    def setUp(self):
        """构造稠密与稀疏排序不同的退款片段，另放一个两路都得高分的过期版本。"""
        self.path = DATASETS_DIR / "dev-refund.json"
        self.dataset = load_dataset(self.path)
        evidence = self.dataset.evidence
        self.corpus = [KnowledgeContextItem(chunk_id=i, content="干扰项") for i in range(1, 6)]
        for index, key in [(0, "channel-rule"), (3, "refund-check"), (4, "delay-rule")]:
            item = evidence[key]
            self.corpus[index] = KnowledgeContextItem(
                chunk_id=index + 1, file_name=item.document, section_title=item.section, content=item.quote,
            )
        self.corpus[0].content += evidence["refund-duration"].quote

        client = QdrantClient(":memory:")
        self.addCleanup(client.close)
        client.create_collection(
            collection_name=config.qdrant_collection,
            vectors_config={"dense": models.VectorParams(size=1, distance=models.Distance.DOT)},
            sparse_vectors_config={"sparse": models.SparseVectorParams()},
        )
        # 旧版本 ID 6 在两路都排第一，漏掉生效过滤条件就会进入结果。
        client.upsert(config.qdrant_collection, points=[
            models.PointStruct(
                id=i, payload={"chunkId": i, "isActiveVersion": i != 6,
                               "documentStatus": "ACTIVE", "versionStatus": "INDEXED"},
                vector={"dense": [float(6 - i if i < 6 else 10)],
                        "sparse": models.SparseVector(indices=[7], values=[float(i)])},
            )
            for i in range(1, 7)
        ])
        self.enterContext(patch("app.rag.vector_store.get_qdrant_client", return_value=client))
        self.dense = self.enterContext(patch("app.rag.embedding_client.embed_text", return_value=[1.0]))
        self.sparse = self.enterContext(patch(
            "app.rag.embedding_client.embed_sparse_text",
            return_value=SparseEmbeddingVector(indices=[7], values=[1.0]),
        ))
        self.rerank = self.enterContext(patch("app.rag.reranker.rerank_knowledge_with_model"))

    def test_four_strategies(self):
        """检查共享向量、C/D 候选顺序和按前三名评分的报告，保留原始候选供复评。"""
        self.rerank.return_value = [self.corpus[i] for i in (0, 3, 4)]
        with TemporaryDirectory() as tmp:
            with (
                patch("sys.argv", ["ablation", str(self.path), "--output-dir", tmp]),
                patch("evaluation.rag.core.corpus.load_corpus", return_value=self.corpus),
                patch("builtins.print"),
            ):
                main()
            runs = {p.stem: RetrievalRun.model_validate_json(p.read_bytes()) for p in Path(tmp).glob("*.json")}
            table = (Path(tmp) / "comparison.md").read_text(encoding="utf-8")

        self.assertEqual(self.dense.call_count, 2)
        self.assertEqual(self.sparse.call_count, 2)
        self.assertEqual(self.rerank.call_count, 2)
        self.assertEqual(runs["dense"].results[0].final_ranking, [1, 2, 3, 4, 5])
        self.assertEqual(runs["sparse"].results[0].final_ranking, [5, 4, 3, 2, 1])
        for i, call in enumerate(self.rerank.call_args_list):
            hybrid = runs["hybrid"].results[i].final_ranking
            self.assertNotIn(6, hybrid)
            self.assertEqual([item.chunk_id for item in call.args[1]], hybrid)
            self.assertEqual(runs["rerank"].results[i].raw_ranking, hybrid)
            self.assertEqual(runs["rerank"].results[i].final_ranking, [1, 4, 5])
        # A 组在第四位才找到第二题的第二个要点，不能把它算进最终 Top 3。
        dense_line = next(line for line in table.splitlines() if line.startswith("| A "))
        self.assertIn("| 100.0% |", dense_line)
        self.assertIn("| 75.0% | 1/2 |", dense_line)
        sparse = runs["sparse"]
        result = evaluate_run(self.dataset, sparse, self.corpus, k=3)
        self.assertIn("稀疏检索", render_markdown(build_report(self.dataset, sparse, result)))

    def test_empty_sparse_and_rerank_failure(self):
        """词项没有交集可以零命中，但重排失败不能冒充成功的混合检索。"""
        self.assertEqual(search_sparse_chunks(SparseEmbeddingVector(indices=[8], values=[1.0])), [])
        self.rerank.side_effect = TimeoutError("重排超时")
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*重排超时"):
            collect_runs(self.dataset)
