import logging

from app.config import config
from app.rag.embedding_client import embed_text
from app.rag.vector_store import search_similar_chunks
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)

def retrieve_knowledge(query: str, top_k: int | None = None) -> list[KnowledgeContextItem]:
    """
    功能描述：对用户问题执行向量检索，并过滤低于相似度阈值的知识片段。
    参数描述：query 为用户问题，top_k 为可选的最大召回数量。
    返回值描述：返回满足最低相似度要求的知识片段列表。
    """
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("检索问题不能为空")

    limit = config.rag_top_k if top_k is None else top_k
    if limit <= 0:
        raise ValueError("检索数量必须大于 0")

    # 将用户问题转换为向量后，调用 Qdrant 获取候选知识片段。
    query_embedding = embed_text(normalized_query)
    results = search_similar_chunks(query_embedding, limit)

    # 在召回结果进入 LLM 上下文前，过滤低相关度知识片段。
    filtered_results = filter_by_score_threshold(results, config.rag_score_threshold)
    logger.info(
        "RAG 检索编排完成，topK=%s，原始命中数=%s，阈值过滤后命中数=%s，相似度阈值=%s",
        limit,
        len(results),
        len(filtered_results),
        config.rag_score_threshold,
    )
    return filtered_results


def filter_by_score_threshold(
    results: list[KnowledgeContextItem],
    score_threshold: float,
) -> list[KnowledgeContextItem]:
    """
    功能描述：过滤相似度低于阈值的知识片段。
    参数描述：results 为向量检索结果，score_threshold 为最低相似度阈值。
    返回值描述：返回相似度大于或等于阈值的知识片段列表。
    """
    if not 0 <= score_threshold <= 1:
        raise ValueError("相似度阈值必须在 0 到 1 之间")

    # 仅保留具有有效分数且满足最低相似度要求的知识片段。
    return [
        item
        for item in results
        if item.score is not None and item.score >= score_threshold
    ]
