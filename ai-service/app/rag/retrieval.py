import logging
from dataclasses import dataclass
from hashlib import sha256

from app.config import config
from app.rag.embedding_client import embed_sparse_text, embed_text
from app.rag.reranker import rerank_knowledge, rerank_knowledge_with_model
from app.rag.vector_store import search_hybrid_chunks, search_similar_chunks
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)

@dataclass(frozen=True)
class RagRetrievalResult:
    """保存原始召回、过滤和最终排名，标明是否因重排异常使用了回退结果。"""

    raw_results: list[KnowledgeContextItem]
    filtered_results: list[KnowledgeContextItem]
    final_results: list[KnowledgeContextItem]
    rerank_fallback: bool = False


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
    功能描述：执行知识库检索，保留各阶段的片段顺序和重排回退状态。
    参数描述：query 为用户问题，top_k 为可选的最大召回数量。
    返回值描述：返回原始召回、过滤、最终结果及重排是否发生回退。
    """
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("检索问题不能为空")

    limit = config.rag_top_k if top_k is None else top_k
    if limit <= 0:
        raise ValueError("检索数量必须大于 0")

    # 将用户问题转换为向量后，调用 Qdrant 获取候选知识片段。
    query_embedding = embed_text(normalized_query)
    results = (
        search_hybrid_chunks(query_embedding, embed_sparse_text(normalized_query), limit)
        if config.rag_hybrid_enabled
        else [
            item.model_copy(update={"retrieval_source": "vector"})
            for item in search_similar_chunks(query_embedding, limit)
        ]
    )

    # 混合检索后的分数不再等价于向量相似度，因此不使用向量阈值裁剪融合结果。
    filtered_results = (
        results
        if config.rag_hybrid_enabled
        else filter_by_score_threshold(results, config.rag_score_threshold)
    )
    final_results = filtered_results
    rerank_fallback = False

    # 开启重排序时，对原始 TopK 候选进行精排，避免固定向量阈值提前丢弃有效片段。
    if config.rag_rerank_enabled:
        try:
            rerank_function = (
                rerank_knowledge_with_model
                if config.rag_rerank_provider == "model"
                else rerank_knowledge
            )
            final_results = rerank_function(
                normalized_query,
                results,
                config.rag_rerank_top_n,
                config.rag_rerank_score_threshold,
            )
        except Exception as error:
            rerank_fallback = True
            logger.exception(
                "RAG 重排序失败，降级为使用向量阈值过滤结果，异常类型=%s",
                type(error).__name__,
            )
            final_results = filtered_results[:config.rag_rerank_top_n]

    logger.info(
        "RAG 检索编排完成，topK=%s，hybrid=%s，原始命中数=%s，向量阈值过滤后命中数=%s，最终命中数=%s，相似度阈值=%s",
        limit,
        config.rag_hybrid_enabled,
        len(results),
        len(filtered_results),
        len(final_results),
        config.rag_score_threshold,
    )
    return RagRetrievalResult(
        raw_results=results,
        filtered_results=filtered_results,
        final_results=final_results,
        rerank_fallback=rerank_fallback,
    )


def fuse_hybrid_results(
    vector_results: list[KnowledgeContextItem],
    keyword_results: list[KnowledgeContextItem],
    *,
    limit: int,
    rrf_k: int,
) -> list[KnowledgeContextItem]:
    """
    功能描述：使用 Reciprocal Rank Fusion 融合向量召回和关键词召回结果。
    参数描述：vector_results 为向量结果，keyword_results 为关键词结果，limit 为返回数量，rrf_k 为 RRF 平滑参数。
    返回值描述：返回按融合分数排序的知识片段。
    """
    if limit <= 0:
        raise ValueError("融合检索数量必须大于 0")
    if rrf_k <= 0:
        raise ValueError("RRF 参数必须大于 0")

    merged: dict[str, KnowledgeContextItem] = {}
    scores: dict[str, float] = {}
    for source, results in (("vector", vector_results), ("keyword", keyword_results)):
        for rank, item in enumerate(results, start=1):
            key = build_context_key(item)
            scores[key] = scores.get(key, 0.0) + 1 / (rrf_k + rank)
            if key not in merged:
                merged[key] = item.model_copy(update={
                    "retrieval_source": merge_retrieval_source(item.retrieval_source, source),
                })
                continue
            merged[key] = merge_context_items(merged[key], item, source)

    ranked_keys = sorted(scores, key=scores.get, reverse=True)
    return [
        merged[key].model_copy(update={
            "hybrid_score": round(scores[key], 6),
            "retrieval_source": merged[key].retrieval_source or "hybrid",
        })
        for key in ranked_keys[:limit]
    ]


def merge_context_items(
    existing: KnowledgeContextItem,
    incoming: KnowledgeContextItem,
    source: str,
) -> KnowledgeContextItem:
    """
    功能描述：合并同一知识片段在不同检索通道中的分数和来源。
    参数描述：existing 为已存在片段，incoming 为新通道片段，source 为新通道名称。
    返回值描述：返回合并后的知识片段。
    """
    retrieval_source = existing.retrieval_source or ""
    return existing.model_copy(update={
        "lexical_score": existing.lexical_score if existing.lexical_score is not None else incoming.lexical_score,
        "retrieval_source": merge_retrieval_source(retrieval_source, source),
    })


def merge_retrieval_source(existing_source: str | None, source: str) -> str:
    """
    功能描述：合并知识片段的检索来源标签。
    参数描述：existing_source 为已有来源标签，source 为新增来源标签。
    返回值描述：返回按首次出现顺序去重后的来源字符串。
    """
    source_parts = [part for part in (existing_source or "").split("+") if part]
    if source not in source_parts:
        source_parts.append(source)
    return "+".join(source_parts)


def build_context_key(item: KnowledgeContextItem) -> str:
    """
    功能描述：为知识片段构造跨检索通道去重键。
    参数描述：item 为知识片段。
    返回值描述：优先使用 chunk_id，其次使用文档和片段序号，最后退化为正文 hash。
    """
    if item.chunk_id is not None:
        return f"chunk:{item.chunk_id}"
    if item.document_id is not None and item.chunk_index is not None:
        return f"document:{item.document_id}:chunk:{item.chunk_index}"
    content_digest = sha256(item.content.encode("utf-8")).hexdigest()
    return f"content:{content_digest}"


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
