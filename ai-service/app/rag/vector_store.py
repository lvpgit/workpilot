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
        with_payload=True,
        limit=top_k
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

    started_at = perf_counter()
    search_result = get_qdrant_client().query_points(
        collection_name=config.qdrant_collection,
        prefetch=[
            models.Prefetch(
                query=query_embedding,
                using="dense",
                limit=max(top_k * 4, 20),
            ),
            models.Prefetch(
                query=models.SparseVector(
                    indices=query_sparse_embedding.indices,
                    values=query_sparse_embedding.values,
                ),
                using="sparse",
                limit=max(top_k * 4, 20),
            ),
        ],
        query=models.FusionQuery(fusion=models.Fusion.RRF),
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
    return KnowledgeContextItem(
        document_id=payload.get("documentId"),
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
