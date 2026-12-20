import argparse
import json
import re
from collections.abc import Callable
from pathlib import Path
from typing import Any

from pydantic import BaseModel, ConfigDict, Field

from app.agent.nodes import decide_retrieval_node, rewrite_retrieval_query_node
from app.config import config
from app.rag.retrieval import RagRetrievalResult, retrieve_knowledge_details
from app.schemas import AgentChatRequest, KnowledgeContextItem
from evaluation import DATASETS_DIR

DEFAULT_CASE_FILE = DATASETS_DIR / "rag_cases.json"
DEFAULT_RESULT_FILE = Path(__file__).with_name("rag_results_reranker.json")


class RagEvaluationCase(BaseModel):
    """功能描述：定义一条 RAG 离线评估用例。"""

    model_config = ConfigDict(populate_by_name=True)

    id: str | None = None
    case_type: str | None = Field(default=None, alias="caseType")
    query: str = Field(min_length=1)
    should_retrieve: bool = Field(alias="shouldRetrieve")
    expected_documents: list[str] = Field(default_factory=list, alias="expectedDocuments")
    expected_heading_paths: list[str] = Field(default_factory=list, alias="expectedHeadingPaths")
    expected_heading_terms: list[str] = Field(default_factory=list, alias="expectedHeadingTerms")
    expected_keywords: list[str] = Field(default_factory=list, alias="expectedKeywords")
    history: list["RagEvaluationConversationTurn"] = Field(default_factory=list)
    expected_rewritten_query: str | None = Field(default=None, alias="expectedRewrittenQuery")
    expected_rewrite_terms: list[str] = Field(default_factory=list, alias="expectedRewriteTerms")


class RagEvaluationConversationTurn(BaseModel):
    """功能描述：定义 query rewrite 使用的一轮精简历史。"""

    model_config = ConfigDict(populate_by_name=True)

    user_message: str = Field(min_length=1, alias="userMessage")
    assistant_answer: str = Field(min_length=1, alias="assistantAnswer")


class RagEvaluationResult(BaseModel):
    """功能描述：记录一条 RAG 离线评估用例的执行结果。"""

    model_config = ConfigDict(populate_by_name=True)

    id: str | None = None
    case_type: str | None = Field(serialization_alias="caseType")
    query: str
    retrieval_query: str = Field(serialization_alias="retrievalQuery")
    expected_rewritten_query: str | None = Field(serialization_alias="expectedRewrittenQuery")
    expected_rewrite_terms: list[str] = Field(serialization_alias="expectedRewriteTerms")
    rewritten_query_matches_expected: bool | None = Field(
        serialization_alias="rewrittenQueryMatchesExpected",
    )
    expected_should_retrieve: bool
    actual_should_retrieve: bool
    retrieval_reason: str
    expected_documents: list[str]
    expected_heading_paths: list[str] = Field(serialization_alias="expectedHeadingPaths")
    expected_heading_terms: list[str] = Field(serialization_alias="expectedHeadingTerms")
    expected_keywords: list[str] = Field(serialization_alias="expectedKeywords")
    raw_hits: list[dict[str, Any]] = Field(serialization_alias="rawHits")
    filtered_hits: list[dict[str, Any]] = Field(serialization_alias="vectorFilteredHits")
    final_hits: list[dict[str, Any]] = Field(serialization_alias="finalHits")
    raw_expected_document_hit: bool | None = Field(
        serialization_alias="rawExpectedDocumentHit",
    )
    filtered_expected_document_hit: bool | None = Field(
        serialization_alias="vectorFilteredExpectedDocumentHit",
    )
    final_expected_document_hit: bool | None = Field(
        serialization_alias="finalExpectedDocumentHit",
    )
    raw_expected_heading_hit: bool | None = Field(
        serialization_alias="rawExpectedHeadingHit",
    )
    filtered_expected_heading_hit: bool | None = Field(
        serialization_alias="vectorFilteredExpectedHeadingHit",
    )
    final_expected_heading_hit: bool | None = Field(
        serialization_alias="finalExpectedHeadingHit",
    )
    raw_expected_keywords_hit: bool | None = Field(
        serialization_alias="rawExpectedKeywordsHit",
    )
    filtered_expected_keywords_hit: bool | None = Field(
        serialization_alias="vectorFilteredExpectedKeywordsHit",
    )
    final_expected_keywords_hit: bool | None = Field(
        serialization_alias="finalExpectedKeywordsHit",
    )


def load_cases(case_file: Path) -> list[RagEvaluationCase]:
    """
    功能描述：从 JSON 文件加载 RAG 离线评估用例。
    参数描述：case_file 为评估用例 JSON 文件路径。
    返回值描述：返回校验后的评估用例列表。
    """
    # 使用 UTF-8 读取中文评估问题，并交由 Pydantic 校验字段结构。
    raw_cases = json.loads(case_file.read_text(encoding="utf-8"))
    return [RagEvaluationCase.model_validate(item) for item in raw_cases]


def decide_should_retrieve(
    query: str,
    history: list[RagEvaluationConversationTurn] | None = None,
) -> tuple[bool, str]:
    """
    功能描述：调用 LangGraph 检索路由节点判断问题是否需要查询知识库。
    参数描述：query 为用户问题。
    返回值描述：返回是否需要检索以及判断原因。
    """
    # 复用正式链路的检索路由节点，确保离线评估与线上行为一致。
    state_update = decide_retrieval_node({
        "request": AgentChatRequest(
            conversation_id="rag-evaluation",
            message=query,
        ),
        "conversation_history": build_conversation_history(history),
    })
    return (
        state_update["should_retrieve"],
        state_update["retrieval_reason"],
    )


def rewrite_query(
    query: str,
    history: list[RagEvaluationConversationTurn] | None = None,
) -> str:
    """
    功能描述：调用正式 query rewrite 节点生成独立检索问题。
    参数描述：query 为当前用户问题，history 为最近精简对话历史。
    返回值描述：返回用于 embedding、Qdrant 和 rerank 的检索问题。
    """
    state_update = rewrite_retrieval_query_node({
        "request": AgentChatRequest(
            conversation_id="rag-evaluation",
            message=query,
        ),
        "conversation_history": build_conversation_history(history),
    })
    return state_update["retrieval_query"]


def build_conversation_history(
    history: list[RagEvaluationConversationTurn] | None,
) -> list[dict[str, str]]:
    """将评估用例历史转换为 AgentState 使用的精简历史格式。"""
    return [
        {
            "user_message": turn.user_message,
            "assistant_answer": turn.assistant_answer,
        }
        for turn in history or []
    ]


def evaluate_case(
    case: RagEvaluationCase,
    route_decider: Callable[
        [str, list[RagEvaluationConversationTurn]],
        tuple[bool, str],
    ] = decide_should_retrieve,
    query_rewriter: Callable[
        [str, list[RagEvaluationConversationTurn]],
        str,
    ] = rewrite_query,
    retriever: Callable[[str], RagRetrievalResult] = retrieve_knowledge_details,
) -> RagEvaluationResult:
    """
    功能描述：执行单条 RAG 离线评估用例。
    参数描述：case 为评估用例，route_decider 为检索路由函数，retriever 为知识检索函数。
    返回值描述：返回单条用例的路由判断、检索命中和文档匹配结果。
    """
    should_retrieve, reason = route_decider(case.query, case.history)
    retrieval_query = (
        query_rewriter(case.query, case.history)
        if should_retrieve
        else case.query
    )

    # 仅在检索路由允许时执行向量查询，避免无关问题消耗 embedding 和 Qdrant 资源。
    retrieval_result = (
        retriever(retrieval_query)
        if should_retrieve
        else RagRetrievalResult(
            raw_results=[],
            filtered_results=[],
            final_results=[],
        )
    )
    raw_hits = [
        build_hit_detail(item)
        for item in retrieval_result.raw_results
    ]
    filtered_hits = [
        build_hit_detail(item)
        for item in retrieval_result.filtered_results
    ]
    final_hits = [
        build_hit_detail(item)
        for item in retrieval_result.final_results
    ]

    # 仅对声明了目标文档的用例统计文档命中情况。
    raw_expected_document_hit = None
    filtered_expected_document_hit = None
    final_expected_document_hit = None
    if case.expected_documents:
        raw_expected_document_hit = matches_expected_document(
            retrieval_result.raw_results,
            case.expected_documents,
        )
        filtered_expected_document_hit = matches_expected_document(
            retrieval_result.filtered_results,
            case.expected_documents,
        )
        final_expected_document_hit = matches_expected_document(
            retrieval_result.final_results,
            case.expected_documents,
        )
    raw_expected_heading_hit = None
    filtered_expected_heading_hit = None
    final_expected_heading_hit = None
    expected_heading_terms = [
        *case.expected_heading_paths,
        *case.expected_heading_terms,
    ]
    if expected_heading_terms:
        raw_expected_heading_hit = matches_expected_heading(
            retrieval_result.raw_results,
            expected_heading_terms,
        )
        filtered_expected_heading_hit = matches_expected_heading(
            retrieval_result.filtered_results,
            expected_heading_terms,
        )
        final_expected_heading_hit = matches_expected_heading(
            retrieval_result.final_results,
            expected_heading_terms,
        )
    raw_expected_keywords_hit = None
    filtered_expected_keywords_hit = None
    final_expected_keywords_hit = None
    if case.expected_keywords:
        raw_expected_keywords_hit = matches_expected_keywords(
            retrieval_result.raw_results,
            case.expected_keywords,
        )
        filtered_expected_keywords_hit = matches_expected_keywords(
            retrieval_result.filtered_results,
            case.expected_keywords,
        )
        final_expected_keywords_hit = matches_expected_keywords(
            retrieval_result.final_results,
            case.expected_keywords,
        )
    rewritten_query_matches_expected = None
    if case.expected_rewritten_query is not None or case.expected_rewrite_terms:
        rewritten_query_matches_expected = matches_expected_rewrite(
            retrieval_query,
            case.expected_rewritten_query,
            case.expected_rewrite_terms,
        )

    return RagEvaluationResult(
        id=case.id,
        case_type=case.case_type,
        query=case.query,
        retrieval_query=retrieval_query,
        expected_rewritten_query=case.expected_rewritten_query,
        expected_rewrite_terms=case.expected_rewrite_terms,
        rewritten_query_matches_expected=rewritten_query_matches_expected,
        expected_should_retrieve=case.should_retrieve,
        actual_should_retrieve=should_retrieve,
        retrieval_reason=reason,
        expected_documents=case.expected_documents,
        expected_heading_paths=case.expected_heading_paths,
        expected_heading_terms=case.expected_heading_terms,
        expected_keywords=case.expected_keywords,
        raw_hits=raw_hits,
        filtered_hits=filtered_hits,
        final_hits=final_hits,
        raw_expected_document_hit=raw_expected_document_hit,
        filtered_expected_document_hit=filtered_expected_document_hit,
        final_expected_document_hit=final_expected_document_hit,
        raw_expected_heading_hit=raw_expected_heading_hit,
        filtered_expected_heading_hit=filtered_expected_heading_hit,
        final_expected_heading_hit=final_expected_heading_hit,
        raw_expected_keywords_hit=raw_expected_keywords_hit,
        filtered_expected_keywords_hit=filtered_expected_keywords_hit,
        final_expected_keywords_hit=final_expected_keywords_hit,
    )


def normalize_query(query: str) -> str:
    """规范化 query，避免标点和空白差异影响 rewrite 评估。"""
    return re.sub(r"[\W_]+", "", query, flags=re.UNICODE).lower()


def matches_expected_rewrite(
    retrieval_query: str,
    expected_rewritten_query: str | None,
    expected_rewrite_terms: list[str],
) -> bool:
    """使用关键语义词优先判断 rewrite 是否保留必要上下文。"""
    normalized_query = normalize_query(retrieval_query)
    if expected_rewrite_terms:
        return all(
            normalize_query(term) in normalized_query
            for term in expected_rewrite_terms
        )
    return normalized_query == normalize_query(expected_rewritten_query or "")


def build_hit_detail(context: KnowledgeContextItem) -> dict[str, Any]:
    """
    功能描述：将知识片段转换为便于阅读的评估命中详情。
    参数描述：context 为检索命中的知识片段。
    返回值描述：返回包含文档、片段和相似度信息的字典。
    """
    return {
        "documentTitle": context.document_title,
        "fileName": context.file_name,
        "chunkId": context.chunk_id,
        "chunkIndex": context.chunk_index,
        "chunkType": context.chunk_type,
        "sectionTitle": context.section_title,
        "headingPath": context.heading_path,
        "preview": build_preview(context.content),
        "score": context.score,
        "lexicalScore": context.lexical_score,
        "hybridScore": context.hybrid_score,
        "retrievalSource": context.retrieval_source,
        "rerankScore": context.rerank_score,
    }


def build_preview(content: str, max_chars: int = 120) -> str:
    """
    功能描述：构造评估结果中展示的知识片段预览。
    参数描述：content 为片段正文，max_chars 为最大字符数。
    返回值描述：返回去除换行后的短预览。
    """
    preview = content.strip().replace("\n", " ")
    if len(preview) > max_chars:
        return preview[:max_chars] + "..."
    return preview


def matches_expected_document(
    contexts: list[KnowledgeContextItem],
    expected_documents: list[str],
) -> bool:
    """
    功能描述：判断检索结果是否命中任一期望文档。
    参数描述：contexts 为检索结果，expected_documents 为允许命中的文档名称列表。
    返回值描述：命中任一期望文档时返回 True，否则返回 False。
    """
    normalized_expected_documents = {
        document_name.strip().lower()
        for document_name in expected_documents
    }

    # 同时匹配文件名与文档标题，兼容上传链路对文档元数据的不同映射方式。
    for context in contexts:
        candidate_names = {
            (context.file_name or "").strip().lower(),
            (context.document_title or "").strip().lower(),
        }
        if candidate_names & normalized_expected_documents:
            return True
    return False


def matches_expected_heading(
    contexts: list[KnowledgeContextItem],
    expected_headings: list[str],
) -> bool:
    """
    功能描述：判断检索结果是否命中任一期望章节路径。
    参数描述：contexts 为检索结果，expected_headings 为允许命中的章节路径、章节标题或章节关键词。
    返回值描述：命中任一期望章节路径时返回 True，否则返回 False。
    """
    normalized_expected_headings = [
        term
        for heading in expected_headings
        for term in build_heading_match_terms(heading)
    ]
    if not normalized_expected_headings:
        return False

    for context in contexts:
        candidate_text = normalize_match_text(" ".join([
            context.heading_path or "",
            context.section_title or "",
        ]))
        if any(
            expected in candidate_text or candidate_text in expected
            for expected in normalized_expected_headings
            if candidate_text
        ):
            return True
    return False


def build_heading_match_terms(heading: str) -> list[str]:
    """
    功能描述：从期望章节路径中提取可用于宽松匹配的章节词。
    参数描述：heading 为完整章节路径、章节标题或章节关键词。
    返回值描述：返回归一化后的匹配词列表。
    """
    terms = [normalize_match_text(heading)]
    terms.extend(
        normalize_match_text(part)
        for part in re.split(r">\s*", heading)
        if part.strip()
    )
    return [
        term
        for term in dict.fromkeys(terms)
        if term
    ]


def matches_expected_keywords(
    contexts: list[KnowledgeContextItem],
    expected_keywords: list[str],
) -> bool:
    """
    功能描述：判断检索结果正文和元数据是否覆盖所有期望关键词。
    参数描述：contexts 为检索结果，expected_keywords 为应被召回证据覆盖的关键词。
    返回值描述：所有关键词都出现时返回 True，否则返回 False。
    """
    normalized_keywords = [
        normalize_match_text(keyword)
        for keyword in expected_keywords
        if keyword.strip()
    ]
    if not normalized_keywords:
        return False

    evidence_text = normalize_match_text(" ".join(
        " ".join([
            context.document_title or "",
            context.file_name or "",
            context.heading_path or "",
            context.section_title or "",
            context.content or "",
        ])
        for context in contexts
    ))
    return all(keyword in evidence_text for keyword in normalized_keywords)


def normalize_match_text(text: str) -> str:
    """
    功能描述：归一化评估匹配文本，降低大小写、空白和常见符号差异影响。
    参数描述：text 为待匹配文本。
    返回值描述：返回用于包含关系判断的文本。
    """
    return re.sub(r"[\s，。、“”‘’；：:;,.!?？！（）()<>《》/\\_-]+", "", text).lower()


def summarize_results(results: list[RagEvaluationResult]) -> dict[str, Any]:
    """
    功能描述：汇总 RAG 离线评估结果。
    参数描述：results 为逐条评估结果列表。
    返回值描述：返回路由准确率、文档命中率和误检索数量等指标。
    """
    total_cases = len(results)
    route_correct_cases = sum(
        result.expected_should_retrieve == result.actual_should_retrieve
        for result in results
    )
    document_cases = [
        result
        for result in results
        if result.expected_documents
    ]
    raw_document_hit_cases = sum(
        result.raw_expected_document_hit is True
        for result in document_cases
    )
    filtered_document_hit_cases = sum(
        result.filtered_expected_document_hit is True
        for result in document_cases
    )
    final_document_hit_cases = sum(
        result.final_expected_document_hit is True
        for result in document_cases
    )
    heading_cases = [
        result
        for result in results
        if result.expected_heading_paths or result.expected_heading_terms
    ]
    raw_heading_hit_cases = sum(
        result.raw_expected_heading_hit is True
        for result in heading_cases
    )
    filtered_heading_hit_cases = sum(
        result.filtered_expected_heading_hit is True
        for result in heading_cases
    )
    final_heading_hit_cases = sum(
        result.final_expected_heading_hit is True
        for result in heading_cases
    )
    keyword_cases = [
        result
        for result in results
        if result.expected_keywords
    ]
    raw_keyword_hit_cases = sum(
        result.raw_expected_keywords_hit is True
        for result in keyword_cases
    )
    filtered_keyword_hit_cases = sum(
        result.filtered_expected_keywords_hit is True
        for result in keyword_cases
    )
    final_keyword_hit_cases = sum(
        result.final_expected_keywords_hit is True
        for result in keyword_cases
    )
    false_retrieval_cases = sum(
        not result.expected_should_retrieve and result.actual_should_retrieve
        for result in results
    )
    retrieved_but_no_result_cases = sum(
        result.actual_should_retrieve and not result.filtered_hits
        for result in results
    )
    retrieved_but_no_raw_result_cases = sum(
        result.actual_should_retrieve and not result.raw_hits
        for result in results
    )
    filtered_out_all_result_cases = sum(
        result.actual_should_retrieve
        and bool(result.raw_hits)
        and not result.filtered_hits
        for result in results
    )
    reranked_but_no_result_cases = sum(
        result.actual_should_retrieve and not result.final_hits
        for result in results
    )
    query_rewrite_cases = [
        result
        for result in results
        if result.expected_rewritten_query is not None or result.expected_rewrite_terms
    ]
    query_rewrite_correct_cases = sum(
        result.rewritten_query_matches_expected is True
        for result in query_rewrite_cases
    )

    # 比例统一保留四位小数，便于多次调参后直接比较结果。
    return {
        "totalCases": total_cases,
        "routeCorrectCases": route_correct_cases,
        "routeAccuracy": calculate_rate(route_correct_cases, total_cases),
        "expectedDocumentCases": len(document_cases),
        "rawExpectedDocumentHitCases": raw_document_hit_cases,
        "rawExpectedDocumentHitRate": calculate_rate(raw_document_hit_cases, len(document_cases)),
        "filteredExpectedDocumentHitCases": filtered_document_hit_cases,
        "filteredExpectedDocumentHitRate": calculate_rate(filtered_document_hit_cases, len(document_cases)),
        "finalExpectedDocumentHitCases": final_document_hit_cases,
        "finalExpectedDocumentHitRate": calculate_rate(final_document_hit_cases, len(document_cases)),
        "expectedHeadingCases": len(heading_cases),
        "rawExpectedHeadingHitCases": raw_heading_hit_cases,
        "rawExpectedHeadingHitRate": calculate_rate(raw_heading_hit_cases, len(heading_cases)),
        "filteredExpectedHeadingHitCases": filtered_heading_hit_cases,
        "filteredExpectedHeadingHitRate": calculate_rate(filtered_heading_hit_cases, len(heading_cases)),
        "finalExpectedHeadingHitCases": final_heading_hit_cases,
        "finalExpectedHeadingHitRate": calculate_rate(final_heading_hit_cases, len(heading_cases)),
        "expectedKeywordCases": len(keyword_cases),
        "rawExpectedKeywordsHitCases": raw_keyword_hit_cases,
        "rawExpectedKeywordsHitRate": calculate_rate(raw_keyword_hit_cases, len(keyword_cases)),
        "filteredExpectedKeywordsHitCases": filtered_keyword_hit_cases,
        "filteredExpectedKeywordsHitRate": calculate_rate(filtered_keyword_hit_cases, len(keyword_cases)),
        "finalExpectedKeywordsHitCases": final_keyword_hit_cases,
        "finalExpectedKeywordsHitRate": calculate_rate(final_keyword_hit_cases, len(keyword_cases)),
        "falseRetrievalCases": false_retrieval_cases,
        "retrievedButNoResultCases": retrieved_but_no_result_cases,
        "retrievedButNoRawResultCases": retrieved_but_no_raw_result_cases,
        "filteredOutAllResultCases": filtered_out_all_result_cases,
        "rerankedButNoResultCases": reranked_but_no_result_cases,
        "ragTopK": config.rag_top_k,
        "ragScoreThreshold": config.rag_score_threshold,
        "ragHybridEnabled": config.rag_hybrid_enabled,
        "ragKeywordTopK": config.rag_keyword_top_k,
        "ragKeywordCandidateLimit": config.rag_keyword_candidate_limit,
        "ragHybridRrfK": config.rag_hybrid_rrf_k,
        "ragRerankEnabled": config.rag_rerank_enabled,
        "ragRerankProvider": config.rag_rerank_provider,
        "ragRerankModel": config.rag_rerank_model,
        "ragRerankModelPathConfigured": bool((config.rag_rerank_model_path or "").strip()),
        "ragRerankPassageMaxChars": config.rag_rerank_passage_max_chars,
        "ragRerankTopN": config.rag_rerank_top_n,
        "ragRerankScoreThreshold": config.rag_rerank_score_threshold,
        "ragQueryRewriteEnabled": config.rag_query_rewrite_enabled,
        "ragQueryRewriteHistoryLimit": config.rag_query_rewrite_history_limit,
        "queryRewriteCases": len(query_rewrite_cases),
        "queryRewriteCorrectCases": query_rewrite_correct_cases,
        "queryRewriteAccuracy": calculate_rate(
            query_rewrite_correct_cases,
            len(query_rewrite_cases),
        ),
        "caseTypeCounts": build_case_type_counts(results),
    }


def calculate_rate(numerator: int, denominator: int) -> float:
    """
    功能描述：计算评估指标比例。
    参数描述：numerator 为命中数量，denominator 为总数量。
    返回值描述：返回保留四位小数的比例，分母为零时返回 0。
    """
    if denominator == 0:
        return 0.0
    return round(numerator / denominator, 4)


def build_case_type_counts(results: list[RagEvaluationResult]) -> dict[str, int]:
    """
    功能描述：按 caseType 汇总评估用例数量。
    参数描述：results 为逐条评估结果列表。
    返回值描述：返回 caseType 到数量的映射。
    """
    counts: dict[str, int] = {}
    for result in results:
        case_type = result.case_type or "unknown"
        counts[case_type] = counts.get(case_type, 0) + 1
    return dict(sorted(counts.items()))


def evaluate_cases(
    cases: list[RagEvaluationCase],
    route_decider: Callable[
        [str, list[RagEvaluationConversationTurn]],
        tuple[bool, str],
    ] = decide_should_retrieve,
    query_rewriter: Callable[
        [str, list[RagEvaluationConversationTurn]],
        str,
    ] = rewrite_query,
    retriever: Callable[[str], RagRetrievalResult] = retrieve_knowledge_details,
) -> tuple[dict[str, Any], list[RagEvaluationResult]]:
    """
    功能描述：批量执行 RAG 离线评估用例并汇总结果。
    参数描述：cases 为评估用例列表，route_decider 为检索路由函数，retriever 为知识检索函数。
    返回值描述：返回汇总指标和逐条执行结果。
    """
    # 按评估集顺序逐条执行，便于日志与结果文件逐项对照。
    results = [
        evaluate_case(case, route_decider, query_rewriter, retriever)
        for case in cases
    ]
    return summarize_results(results), results


def parse_args() -> argparse.Namespace:
    """
    功能描述：解析 RAG 离线评估脚本的命令行参数。
    参数描述：无。
    返回值描述：返回命令行参数对象。
    """
    parser = argparse.ArgumentParser(description="执行 RAG 离线评估")
    parser.add_argument(
        "--cases",
        type=Path,
        default=DEFAULT_CASE_FILE,
        help="评估用例 JSON 文件路径",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=DEFAULT_RESULT_FILE,
        help="评估结果 JSON 文件路径",
    )
    return parser.parse_args()


def main() -> None:
    """
    功能描述：执行 RAG 离线评估并输出 JSON 报告。
    参数描述：无。
    返回值描述：无。
    """
    args = parse_args()
    summary, results = evaluate_cases(load_cases(args.cases))

    # 将评估结果写入独立文件，避免误覆盖评估用例。
    report = {
        "summary": summary,
        "results": [
            result.model_dump(by_alias=True)
            for result in results
        ],
    }
    args.output.write_text(
        json.dumps(report, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    print(f"评估结果已写入：{args.output}")

if __name__ == "__main__":
    main()
