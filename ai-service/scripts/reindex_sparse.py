"""给已有知识库重建中文 BM25 索引。默认只预检，暂停知识库写入后再加 --apply。"""

import argparse

from qdrant_client import QdrantClient, models

from app.config import config
from app.rag.embedding_client import embed_sparse_text
from app.rag.vector_store import get_qdrant_client


def build_updates(client: QdrantClient, collection: str) -> list[models.PointVectors]:
    """从所有版本的片段还原入库文本，先完整编码并校验，再返回仅含 sparse 的更新列表。"""
    updates = []
    offset = None
    while True:
        points, offset = client.scroll(
            collection, offset=offset, limit=128, with_vectors=False,
            with_payload=["chunkId", "headingPath", "content"],
        )
        for point in points:
            payload = point.payload or {}
            content = (payload.get("content") or "").strip()
            if not content or payload.get("chunkId") is None:
                raise ValueError(f"点 {point.id} 缺少知识片段 ID 或正文，停止重建")

            # 与 Java KnowledgeIndexService.buildEmbeddingText 保持一致。
            heading = (payload.get("headingPath") or "").strip()
            text = f"标题路径：{heading}\n正文：{content}" if heading else content
            vector = embed_sparse_text(text, is_document=True)
            updates.append(models.PointVectors(
                id=point.id,
                vector={"sparse": models.SparseVector(indices=vector.indices, values=vector.values)},
            ))
        if offset is None:
            return updates


def main() -> None:
    """预检本机配置的知识库；显式确认后备份集合、开启 IDF，并原位更新稀疏向量。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="创建集合快照后写入新稀疏索引")
    args = parser.parse_args()
    client = get_qdrant_client()
    name = config.qdrant_collection
    params = client.get_collection(name).config.params
    if config.sparse_embedding_model.lower() != "qdrant/bm25":
        raise ValueError("此脚本只用于 Qdrant/bm25")
    if "dense" not in params.vectors or "sparse" not in (params.sparse_vectors or {}):
        raise ValueError(f"{name} 不是 dense + sparse 知识库集合")

    count = client.count(name, exact=True).count
    updates = build_updates(client, name)
    if len(updates) != count or client.count(name, exact=True).count != count:
        raise RuntimeError("预检期间片段数量变化，请暂停写入后重试")
    print(f"{name}：预检通过，共 {count} 个片段（含历史版本）")
    if not args.apply or not updates:
        print("未写入任何数据")
        return

    snapshot = client.create_snapshot(name, wait=True)
    if not snapshot:
        raise RuntimeError("未取得集合快照，停止写入")
    print(f"重建前快照：{snapshot.name}", flush=True)
    if params.sparse_vectors["sparse"].modifier != models.Modifier.IDF:
        client.update_collection(name, sparse_vectors_config={
            "sparse": models.SparseVectorParams(modifier=models.Modifier.IDF),
        })
        if client.get_collection(name).config.params.sparse_vectors["sparse"].modifier != models.Modifier.IDF:
            raise RuntimeError("未能开启 IDF，停止写入")

    # update_vectors 只替换指定的命名向量；不要用 upsert 覆盖整个点。
    for start in range(0, count, 512):
        client.update_vectors(name, points=updates[start:start + 512], wait=True)
    print(f"已更新 {count} 个稀疏向量，IDF 已开启")


if __name__ == "__main__":
    main()
