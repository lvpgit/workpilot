"""
Qdrant 原生 dense + sparse hybrid search 最小验证脚本。

运行前确保：
1. Qdrant 服务已启动并可通过 QDRANT_URL 访问。
2. 当前 Python 环境已安装 qdrant-client[fastembed] 或 fastembed。
3. 首次运行 FastEmbed 模型可能需要下载模型文件。
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass

from fastembed import SparseTextEmbedding, TextEmbedding
from qdrant_client import QdrantClient, models


DEFAULT_COLLECTION = "workpilot_hybrid_smoke_test"
DEFAULT_QDRANT_URL = "http://localhost:6333"
DEFAULT_DENSE_MODEL = "BAAI/bge-small-zh-v1.5"
DEFAULT_SPARSE_MODEL = "Qdrant/bm25"
DENSE_VECTOR_NAME = "dense"
SPARSE_VECTOR_NAME = "sparse"


@dataclass(frozen=True)
class SmokeDocument:
    """功能描述：保存 smoke test 使用的最小测试文档。"""

    point_id: int
    title: str
    content: str


def build_demo_documents() -> list[SmokeDocument]:
    """
    功能描述：构造用于验证 dense+sparse 混合检索的测试文档。
    返回值描述：返回少量带有标题和正文的测试文档。
    """
    return [
        SmokeDocument(
            1,
            "账号登录与 VPN",
            "员工在公司网络外访问工作台前，需要先连接 VPN，再使用企业账号登录。",
        ),
        SmokeDocument(
            2,
            "重复扣款处理",
            "发现用户重复扣款时，应先暂停支付渠道，并核对支付网关流水和订单状态。",
        ),
        SmokeDocument(
            3,
            "发票冲红",
            "已开具发票信息填写错误时，需要先发起发票冲红，再重新开具正确发票。",
        ),
        SmokeDocument(
            4,
            "生产故障响应",
            "一级生产故障要求值班人员五分钟内响应，并持续同步处理进度。",
        ),
    ]


def parse_args() -> argparse.Namespace:
    """
    功能描述：解析命令行参数。
    返回值描述：返回脚本运行参数。
    """
    parser = argparse.ArgumentParser(description="Smoke test Qdrant native hybrid search.")
    parser.add_argument("--qdrant-url", default=DEFAULT_QDRANT_URL)
    parser.add_argument("--collection", default=DEFAULT_COLLECTION)
    parser.add_argument("--dense-model", default=DEFAULT_DENSE_MODEL)
    parser.add_argument("--dense-model-path", default=None)
    parser.add_argument("--sparse-model", default=DEFAULT_SPARSE_MODEL)
    parser.add_argument("--sparse-model-path", default=None)
    parser.add_argument("--query", default="在公司网络外访问工作台需要先做什么？")
    parser.add_argument("--limit", type=int, default=3)
    parser.add_argument("--keep-collection", action="store_true")
    return parser.parse_args()


def main() -> None:
    """
    功能描述：执行 Qdrant 原生 hybrid search 最小验证流程。
    返回值描述：无返回值，直接打印建库和查询结果。
    """
    args = parse_args()
    documents = build_demo_documents()
    dense_model = TextEmbedding(
        model_name=args.dense_model,
        specific_model_path=args.dense_model_path,
    )
    sparse_model = SparseTextEmbedding(
        model_name=args.sparse_model,
        specific_model_path=args.sparse_model_path,
    )
    client = QdrantClient(url=args.qdrant_url)

    print(f"Qdrant URL: {args.qdrant_url}")
    print(f"Collection: {args.collection}")
    print(f"Dense model: {args.dense_model}")
    print(f"Dense model path: {args.dense_model_path or '<fastembed cache>'}")
    print(f"Sparse model: {args.sparse_model}")
    print(f"Sparse model path: {args.sparse_model_path or '<fastembed cache>'}")

    dense_vectors = list(dense_model.embed([document.content for document in documents]))
    sparse_vectors = list(sparse_model.embed([document.content for document in documents]))
    dense_size = len(dense_vectors[0])

    recreate_collection(
        client=client,
        collection_name=args.collection,
        dense_size=dense_size,
    )
    upsert_documents(
        client=client,
        collection_name=args.collection,
        documents=documents,
        dense_vectors=dense_vectors,
        sparse_vectors=sparse_vectors,
    )

    query_dense_vector = next(dense_model.embed([args.query])).tolist()
    query_sparse_vector = to_qdrant_sparse_vector(next(sparse_model.embed([args.query])))
    response = query_hybrid(
        client=client,
        collection_name=args.collection,
        query_dense_vector=query_dense_vector,
        query_sparse_vector=query_sparse_vector,
        limit=args.limit,
    )
    print_results(args.query, response.points)

    if not args.keep_collection:
        client.delete_collection(args.collection)
        print(f"\nDeleted smoke collection: {args.collection}")


def recreate_collection(
    client: QdrantClient,
    collection_name: str,
    dense_size: int,
) -> None:
    """
    功能描述：重建包含 dense vector 和 sparse vector 的临时 Qdrant collection。
    参数描述：client 为 Qdrant 客户端，collection_name 为集合名，dense_size 为稠密向量维度。
    返回值描述：无返回值。
    """
    if client.collection_exists(collection_name):
        client.delete_collection(collection_name)

    client.create_collection(
        collection_name=collection_name,
        vectors_config={
            DENSE_VECTOR_NAME: models.VectorParams(
                size=dense_size,
                distance=models.Distance.COSINE,
            )
        },
        sparse_vectors_config={
            SPARSE_VECTOR_NAME: models.SparseVectorParams(),
        },
    )
    print(f"Created collection with dense_size={dense_size}")


def upsert_documents(
    client: QdrantClient,
    collection_name: str,
    documents: list[SmokeDocument],
    dense_vectors: list,
    sparse_vectors: list,
) -> None:
    """
    功能描述：向 Qdrant 写入同时包含 dense 和 sparse 向量的测试点。
    参数描述：documents 为测试文档，dense_vectors 和 sparse_vectors 为 FastEmbed 输出。
    返回值描述：无返回值。
    """
    points = []
    for document, dense_vector, sparse_vector in zip(documents, dense_vectors, sparse_vectors):
        points.append(
            models.PointStruct(
                id=document.point_id,
                vector={
                    DENSE_VECTOR_NAME: dense_vector.tolist(),
                    SPARSE_VECTOR_NAME: to_qdrant_sparse_vector(sparse_vector),
                },
                payload={
                    "title": document.title,
                    "content": document.content,
                },
            )
        )

    client.upsert(collection_name=collection_name, points=points)
    print(f"Upserted points: {len(points)}")


def to_qdrant_sparse_vector(sparse_vector) -> models.SparseVector:
    """
    功能描述：将 FastEmbed sparse vector 转换为 Qdrant SparseVector。
    参数描述：sparse_vector 为 FastEmbed 输出，包含 indices 和 values。
    返回值描述：返回 Qdrant sparse vector 模型。
    """
    return models.SparseVector(
        indices=sparse_vector.indices.tolist(),
        values=sparse_vector.values.tolist(),
    )


def query_hybrid(
    client: QdrantClient,
    collection_name: str,
    query_dense_vector: list[float],
    query_sparse_vector: models.SparseVector,
    limit: int,
) -> models.QueryResponse:
    """
    功能描述：使用 Qdrant prefetch + FusionQuery 执行原生混合检索。
    参数描述：query_dense_vector 为稠密查询向量，query_sparse_vector 为稀疏查询向量，limit 为返回数量。
    返回值描述：返回 Qdrant 查询响应。
    """
    return client.query_points(
        collection_name=collection_name,
        prefetch=[
            models.Prefetch(
                query=query_dense_vector,
                using=DENSE_VECTOR_NAME,
                limit=max(limit * 2, 10),
            ),
            models.Prefetch(
                query=query_sparse_vector,
                using=SPARSE_VECTOR_NAME,
                limit=max(limit * 2, 10),
            ),
        ],
        query=models.FusionQuery(fusion=models.Fusion.RRF),
        limit=limit,
        with_payload=True,
    )


def print_results(query: str, points: list[models.ScoredPoint]) -> None:
    """
    功能描述：打印 hybrid search 查询结果。
    参数描述：query 为查询文本，points 为 Qdrant 返回点。
    返回值描述：无返回值。
    """
    print(f"\nQuery: {query}")
    print("Hybrid results:")
    for rank, point in enumerate(points, start=1):
        payload = point.payload or {}
        print(
            f"{rank}. id={point.id}, score={point.score:.6f}, "
            f"title={payload.get('title')}, content={payload.get('content')}"
        )


if __name__ == "__main__":
    main()
