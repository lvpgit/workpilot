import logging

from app.config import config
from app.rag.embedding_client import embed_text
from app.rag.vector_store import search_similar_chunks
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)

def retrieve_knowledge(query: str, top_k: int | None = None) -> list[KnowledgeContextItem]:
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("检索问题不能为空")

    limit = config.rag_top_k if top_k is None else top_k
    if limit <= 0:
        raise ValueError("检索数量必须大于 0")

    query_embedding = embed_text(normalized_query)
    results = search_similar_chunks(query_embedding, limit)
    logger.info("RAG 检索编排完成，topK=%s，命中数=%s", limit, len(results))
    return results
