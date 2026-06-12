import math
import re
from collections import Counter
from functools import lru_cache
from time import perf_counter

from app.config import config
from app.rag.vector_store import get_qdrant_client, to_knowledge_context
from app.schemas import KnowledgeContextItem

_LATIN_OR_NUMBER_PATTERN = re.compile(r"[a-zA-Z0-9]+")
_CJK_PATTERN = re.compile(r"[\u4e00-\u9fff]+")


def search_keyword_chunks(query: str, top_k: int | None = None) -> list[KnowledgeContextItem]:
    """
    功能描述：使用轻量 BM25 在 Qdrant payload 中执行关键词检索。
    参数描述：query 为检索问题，top_k 为返回的最大片段数量。
    返回值描述：返回按词法相关性排序的知识片段。
    """
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("关键词检索问题不能为空")

    limit = config.rag_keyword_top_k if top_k is None else top_k
    if limit <= 0:
        raise ValueError("关键词检索数量必须大于 0")

    started_at = perf_counter()
    query_terms = tokenize(normalized_query)
    if not query_terms:
        return []

    documents = load_keyword_documents(config.rag_keyword_candidate_limit)
    scored_items = score_bm25(query_terms, documents)
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    # 延迟导入 logging，避免模块加载时为测试增加全局副作用。
    import logging

    logging.getLogger(__name__).info(
        "关键词检索完成，候选数=%s，topK=%s，命中数=%s，耗时=%s ms",
        len(documents),
        limit,
        len(scored_items),
        elapsed_ms,
    )
    return [
        item.model_copy(update={
            "lexical_score": score,
            "retrieval_source": merge_retrieval_source(item.retrieval_source, "keyword"),
        })
        for item, score in scored_items[:limit]
    ]


@lru_cache(maxsize=4)
def load_keyword_documents(candidate_limit: int) -> tuple[tuple[KnowledgeContextItem, Counter[str], int], ...]:
    """
    功能描述：从 Qdrant payload 加载关键词检索候选，并缓存其分词结果。
    参数描述：candidate_limit 为最多加载的知识片段数量。
    返回值描述：返回知识片段、词频和文档长度元组。
    """
    items = scroll_knowledge_contexts(candidate_limit)
    documents = []
    for item in items:
        terms = tokenize(build_keyword_text(item))
        term_counts = Counter(terms)
        documents.append((item, term_counts, sum(term_counts.values())))
    return tuple(documents)


def scroll_knowledge_contexts(candidate_limit: int) -> list[KnowledgeContextItem]:
    """
    功能描述：分页读取 Qdrant collection 中的知识片段 payload。
    参数描述：candidate_limit 为最多读取的片段数量。
    返回值描述：返回知识片段列表。
    """
    client = get_qdrant_client()
    items: list[KnowledgeContextItem] = []
    offset = None
    while len(items) < candidate_limit:
        batch_limit = min(128, candidate_limit - len(items))
        points, offset = client.scroll(
            collection_name=config.qdrant_collection,
            limit=batch_limit,
            offset=offset,
            with_payload=True,
            with_vectors=False,
        )
        if not points:
            break
        items.extend(to_knowledge_context(point.payload or {}, None) for point in points)
        if offset is None:
            break
    return items


def score_bm25(
    query_terms: list[str],
    documents: tuple[tuple[KnowledgeContextItem, Counter[str], int], ...],
) -> list[tuple[KnowledgeContextItem, float]]:
    """
    功能描述：根据 BM25 公式计算候选片段的词法相关性。
    参数描述：query_terms 为查询分词，documents 为候选片段词频信息。
    返回值描述：返回按 BM25 分数降序排序的片段和分数。
    """
    if not documents:
        return []

    total_documents = len(documents)
    average_length = sum(length for _, _, length in documents) / total_documents
    document_frequency = Counter({
        term: sum(1 for _, term_counts, _ in documents if term in term_counts)
        for term in set(query_terms)
    })
    query_term_counts = Counter(query_terms)
    scored_items: list[tuple[KnowledgeContextItem, float]] = []

    for item, term_counts, document_length in documents:
        score = 0.0
        for term, query_count in query_term_counts.items():
            term_frequency = term_counts.get(term, 0)
            if term_frequency == 0:
                continue
            score += query_count * bm25_term_score(
                term_frequency,
                document_frequency[term],
                document_length,
                average_length,
                total_documents,
            )
        if score > 0:
            scored_items.append((item, round(score, 6)))

    return sorted(scored_items, key=lambda pair: pair[1], reverse=True)


def bm25_term_score(
    term_frequency: int,
    document_frequency: int,
    document_length: int,
    average_length: float,
    total_documents: int,
) -> float:
    """
    功能描述：计算单个词项的 BM25 贡献分。
    参数描述：term_frequency 为词频，document_frequency 为文档频次，其余为长度统计。
    返回值描述：返回单词项 BM25 分数。
    """
    k1 = 1.5
    b = 0.75
    idf = math.log(1 + (total_documents - document_frequency + 0.5) / (document_frequency + 0.5))
    length_factor = 1 - b + b * document_length / max(average_length, 1)
    return idf * (term_frequency * (k1 + 1)) / (term_frequency + k1 * length_factor)


def build_keyword_text(item: KnowledgeContextItem) -> str:
    """
    功能描述：构造关键词检索使用的文本，将标题路径和正文合并。
    参数描述：item 为知识片段。
    返回值描述：返回用于词法检索的文本。
    """
    return " ".join([
        item.document_title or "",
        item.file_name or "",
        item.heading_path or "",
        item.section_title or "",
        item.content or "",
    ])


def tokenize(text: str) -> list[str]:
    """
    功能描述：对中英文混合文本做轻量分词。
    参数描述：text 为待分词文本。
    返回值描述：返回英文/数字词、中文连续片段、中文单字和中文 bigram。
    """
    lowered = text.lower()
    terms = _LATIN_OR_NUMBER_PATTERN.findall(lowered)
    for cjk_text in _CJK_PATTERN.findall(lowered):
        if len(cjk_text) == 1:
            terms.append(cjk_text)
            continue
        terms.append(cjk_text)
        terms.extend(cjk_text)
        terms.extend(cjk_text[index:index + 2] for index in range(len(cjk_text) - 1))
    return terms


def merge_retrieval_source(existing_source: str | None, source: str) -> str:
    """
    功能描述：合并检索来源标签。
    参数描述：existing_source 为已有来源，source 为新增来源。
    返回值描述：返回去重后的来源标签。
    """
    sources = [item for item in (existing_source or "").split("+") if item]
    if source not in sources:
        sources.append(source)
    return "+".join(sources)
