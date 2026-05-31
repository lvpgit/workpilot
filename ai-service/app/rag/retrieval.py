import logging
from dataclasses import dataclass

from app.config import config
from app.rag.embedding_client import embed_text
from app.rag.reranker import rerank_knowledge
from app.rag.vector_store import search_similar_chunks
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class RagRetrievalResult:
    """功能描述：保存 RAG 原始召回、向量阈值过滤和最终精排结果。"""

    raw_results: list[KnowledgeContextItem]
    filtered_results: list[KnowledgeContextItem]
    final_results: list[KnowledgeContextItem]


def retrieve_knowledge(query: str, top_k: int | None = None) -> list[KnowledgeContextItem]:
    """
    功能描述：对用户问题执行向量检索，并过滤低于相似度阈值的知识片段。
    参数描述：query 为用户问题，top_k 为可选的最大召回数量。
    返回值描述：返回满足最低相似度要求的知识片段列表。
    """
    return retrieve_knowledge_details(query, top_k).final_results


def retrieve_knowledge_details(
    query: str,
    top_k: int | None = None,
) -> RagRetrievalResult:
    """
    功能描述：对用户问题执行向量检索，并同时返回原始召回结果和阈值过滤后的知识片段。
    参数描述：query 为用户问题，top_k 为可选的最大召回数量。
    返回值描述：返回包含原始召回结果和过滤后结果的 RAG 检索详情。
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

    # 保留向量阈值过滤结果，用于评估固定阈值对召回质量的影响。
    filtered_results = filter_by_score_threshold(results, config.rag_score_threshold)
    final_results = filtered_results

    # 开启重排序时，对原始 TopK 候选进行精排，避免固定向量阈值提前丢弃有效片段。
    if config.rag_rerank_enabled:
        try:
            final_results = rerank_knowledge(
                normalized_query,
                results,
                config.rag_rerank_top_n,
                config.rag_rerank_score_threshold,
            )
        except Exception as error:
            logger.exception(
                "RAG 重排序失败，降级为使用向量阈值过滤结果，异常类型=%s",
                type(error).__name__,
            )
            final_results = filtered_results[:config.rag_rerank_top_n]

    logger.info(
        "RAG 检索编排完成，topK=%s，原始命中数=%s，向量阈值过滤后命中数=%s，最终命中数=%s，相似度阈值=%s",
        limit,
        len(results),
        len(filtered_results),
        len(final_results),
        config.rag_score_threshold,
    )
    return RagRetrievalResult(
        raw_results=results,
        filtered_results=filtered_results,
        final_results=final_results,
    )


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
