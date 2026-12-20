"""离线验证中文 BM25 编码和已有知识片段重建，不调用稠密向量服务。"""

from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from qdrant_client import QdrantClient, models

from app.config import config
from app.rag.embedding_client import (
    embed_knowledge_text, embed_sparse_text, get_sparse_embedding_model, tokenize_bm25,
)
from scripts.reindex_sparse import build_updates


class SparseEmbeddingTest(TestCase):
    """验证查询、入库和存量重建使用相同词项，且文档与查询的权重不同。"""

    def setUp(self):
        """用空的本地模型目录运行无需权重文件的 BM25，隔离开发机配置。"""
        folder = self.enterContext(TemporaryDirectory())
        self.enterContext(patch.object(config, "sparse_embedding_model", "Qdrant/bm25"))
        self.enterContext(patch.object(config, "sparse_embedding_model_path", folder))
        get_sparse_embedding_model.cache_clear()
        self.addCleanup(get_sparse_embedding_model.cache_clear)

    def test_query_and_document(self):
        """中文切词不破坏业务标识；查询去重计单位权重，文档计算词频，稠密侧仍收原文。"""
        text = "ＩＴ部门VPN登录报错PUR-301，密码被锁定，密码如何恢复？"
        words = tokenize_bm25(text).split()
        self.assertTrue({"it", "vpn", "pur_301", "pur", "301", "密码", "锁定"} <= set(words))
        query = embed_sparse_text(text)
        with patch("app.rag.embedding_client.embed_text", return_value=[1.0]) as dense:
            _, document = embed_knowledge_text(text)
        dense.assert_called_once_with(text)
        self.assertCountEqual(document.indices, query.indices)
        self.assertEqual(len(query.indices), len(set(words)))
        self.assertEqual(set(query.values), {1.0})
        self.assertGreater(max(document.values), min(document.values))

    def test_rebuild_preserves_history(self):
        """按 Qdrant 点 ID 更新历史版本，保留原稠密向量、片段 ID 和版本状态。"""
        client = QdrantClient(":memory:")
        self.addCleanup(client.close)
        client.create_collection(
            "kb", vectors_config={"dense": models.VectorParams(size=1, distance=models.Distance.DOT)},
            sparse_vectors_config={"sparse": models.SparseVectorParams(modifier=models.Modifier.IDF)},
        )
        payload = {"chunkId": 23, "headingPath": "账号", "content": "密码锁定", "isActiveVersion": False}
        client.upsert("kb", [models.PointStruct(id=7, vector={"dense": [2.0]}, payload=payload)])
        client.update_vectors("kb", points=build_updates(client, "kb"))
        point = client.retrieve("kb", [7], with_vectors=True)[0]
        self.assertEqual(point.payload, payload)
        self.assertEqual(point.vector["dense"], [2.0])
        expected = embed_sparse_text("标题路径：账号\n正文：密码锁定", is_document=True)
        self.assertCountEqual(point.vector["sparse"].indices, expected.indices)
