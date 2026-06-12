from functools import lru_cache
import logging
from time import perf_counter

from app.config import config
from app.schemas import KnowledgeContextItem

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
