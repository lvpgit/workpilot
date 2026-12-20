from functools import lru_cache
import logging
from time import perf_counter

from app.config import config
from app.schemas import KnowledgeContextItem, SparseEmbeddingVector

logger = logging.getLogger(__name__)


@lru_cache(maxsize=1)
def get_qdrant_client():
    from qdrant_client import QdrantClient

    return QdrantClient(url=config.qdrant_url)


def active_knowledge_filter():
    """
    功能描述：构造知识库检索过滤条件，只召回当前激活且索引完成的文档版本。
    返回值描述：Qdrant Filter 对象。
    """
    from qdrant_client import models

    return models.Filter(
        must=[
            models.FieldCondition(key="isActiveVersion", match=models.MatchValue(value=True)),
            models.FieldCondition(key="documentStatus", match=models.MatchValue(value="ACTIVE")),
            models.FieldCondition(key="versionStatus", match=models.MatchValue(value="INDEXED")),
        ]
    )


def search_similar_chunks(query_embedding: list[float], top_k: int = 5) -> list[KnowledgeContextItem]:
    """
    查询相似的片段
    :param query_embedding: 查询向量
    :param top_k: 返回的相似片段数量
    :return: 相似片段列表
    """
    if not query_embedding:
        raise ValueError("查询向量不能为空")
    if top_k <= 0:
        raise ValueError("检索数量必须大于 0")

    started_at = perf_counter()
    search_result = get_qdrant_client().query_points(
        collection_name=config.qdrant_collection,
        query=query_embedding,
        using="dense",
        query_filter=active_knowledge_filter(),
        with_payload=True,
        limit=top_k,
    ).points
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "Qdrant 检索完成，collection=%s，topK=%s，命中数=%s，耗时=%s ms",
        config.qdrant_collection,
        top_k,
        len(search_result),
        elapsed_ms,
    )

    return [to_knowledge_context(item.payload or {}, item.score) for item in search_result]


def search_sparse_chunks(
    query_sparse_embedding: SparseEmbeddingVector, top_k: int = 5,
) -> list[KnowledgeContextItem]:
    """用 BM25 稀疏查询向量单独检索 Qdrant，按得分返回最多 top_k 个生效片段。"""
    from qdrant_client import models

    if not query_sparse_embedding.indices or not query_sparse_embedding.values:
        raise ValueError("稀疏查询向量不能为空")
    if top_k <= 0:
        raise ValueError("检索数量必须大于 0")

    # 与 RRF 的稀疏分支共用向量字段和版本过滤条件，不套用稠密向量的相似度阈值。
    points = get_qdrant_client().query_points(
        collection_name=config.qdrant_collection,
        query=models.SparseVector(
            indices=query_sparse_embedding.indices, values=query_sparse_embedding.values,
        ),
        using="sparse",
        query_filter=active_knowledge_filter(),
        with_payload=True,
        limit=top_k,
    ).points
    return [to_knowledge_context(point.payload or {}, point.score) for point in points]


def search_hybrid_chunks(
    query_embedding: list[float],
    query_sparse_embedding: SparseEmbeddingVector,
    top_k: int = 5,
) -> list[KnowledgeContextItem]:
    """
    功能描述：使用 Qdrant 原生 dense+sparse hybrid search 检索知识片段。
    参数描述：query_embedding 为 dense 查询向量，query_sparse_embedding 为 sparse 查询向量，top_k 为返回数量。
    返回值描述：返回按 Qdrant RRF 融合排序的知识片段。
    """
    if not query_embedding:
        raise ValueError("查询向量不能为空")
    if not query_sparse_embedding.indices or not query_sparse_embedding.values:
        raise ValueError("稀疏查询向量不能为空")
    if top_k <= 0:
        raise ValueError("检索数量必须大于 0")

    from qdrant_client import models

    active_filter = active_knowledge_filter()
    started_at = perf_counter()
    search_result = get_qdrant_client().query_points(
        collection_name=config.qdrant_collection,
        prefetch=[
            models.Prefetch(
                query=query_embedding,
                using="dense",
                filter=active_filter,
                limit=max(top_k * 4, 20),
            ),
            models.Prefetch(
                query=models.SparseVector(
                    indices=query_sparse_embedding.indices,
                    values=query_sparse_embedding.values,
                ),
                using="sparse",
                filter=active_filter,
                limit=max(top_k * 4, 20),
            ),
        ],
        query=models.FusionQuery(fusion=models.Fusion.RRF),
        query_filter=active_filter,
        with_payload=True,
        limit=top_k,
    ).points
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "Qdrant 原生混合检索完成，collection=%s，topK=%s，命中数=%s，耗时=%s ms",
        config.qdrant_collection,
        top_k,
        len(search_result),
        elapsed_ms,
    )

    return [
        to_knowledge_context(item.payload or {}, item.score).model_copy(update={
            "hybrid_score": item.score,
            "retrieval_source": "qdrant_hybrid",
        })
        for item in search_result
    ]


def to_knowledge_context(payload: dict, score: float | None) -> KnowledgeContextItem:
    """
    功能描述：将 Qdrant payload 转换为 Agent 内部使用的知识片段结构。
    参数描述：payload 为 Qdrant 点 payload，score 为检索得分。
    返回值描述：知识片段上下文对象。
    """
    return KnowledgeContextItem(
        document_id=payload.get("documentId"),
        document_version_id=payload.get("documentVersionId"),
        version_no=payload.get("versionNo"),
        document_title=payload.get("documentTitle"),
        file_name=payload.get("fileName"),
        chunk_id=payload.get("chunkId"),
        chunk_index=payload.get("chunkIndex"),
        chunk_type=payload.get("chunkType"),
        section_title=payload.get("sectionTitle"),
        heading_path=payload.get("headingPath"),
        content=payload.get("content", ""),
        char_count=payload.get("charCount"),
        start_offset=payload.get("startOffset"),
        end_offset=payload.get("endOffset"),
        prev_chunk_index=payload.get("prevChunkIndex"),
        next_chunk_index=payload.get("nextChunkIndex"),
        score=score,
    )
