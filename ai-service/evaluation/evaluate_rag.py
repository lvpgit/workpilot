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

DEFAULT_CASE_FILE = Path(__file__).with_name("rag_cases.json")
DEFAULT_RESULT_FILE = Path(__file__).with_name("rag_results.json")


class RagEvaluationCase(BaseModel):
    """功能描述：定义一条 RAG 离线评估用例。"""

    model_config = ConfigDict(populate_by_name=True)

    query: str = Field(min_length=1)
    should_retrieve: bool = Field(alias="shouldRetrieve")
    expected_documents: list[str] = Field(default_factory=list, alias="expectedDocuments")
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
    rewritten_query_matches_expected = None
    if case.expected_rewritten_query is not None or case.expected_rewrite_terms:
        rewritten_query_matches_expected = matches_expected_rewrite(
            retrieval_query,
            case.expected_rewritten_query,
            case.expected_rewrite_terms,
        )

    return RagEvaluationResult(
        query=case.query,
        retrieval_query=retrieval_query,
        expected_rewritten_query=case.expected_rewritten_query,
        expected_rewrite_terms=case.expected_rewrite_terms,
        rewritten_query_matches_expected=rewritten_query_matches_expected,
        expected_should_retrieve=case.should_retrieve,
        actual_should_retrieve=should_retrieve,
        retrieval_reason=reason,
        expected_documents=case.expected_documents,
        raw_hits=raw_hits,
        filtered_hits=filtered_hits,
        final_hits=final_hits,
        raw_expected_document_hit=raw_expected_document_hit,
        filtered_expected_document_hit=filtered_expected_document_hit,
        final_expected_document_hit=final_expected_document_hit,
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
        "score": context.score,
        "rerankScore": context.rerank_score,
    }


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
        "falseRetrievalCases": false_retrieval_cases,
        "retrievedButNoResultCases": retrieved_but_no_result_cases,
        "retrievedButNoRawResultCases": retrieved_but_no_raw_result_cases,
        "filteredOutAllResultCases": filtered_out_all_result_cases,
        "rerankedButNoResultCases": reranked_but_no_result_cases,
        "ragTopK": config.rag_top_k,
        "ragScoreThreshold": config.rag_score_threshold,
        "ragRerankEnabled": config.rag_rerank_enabled,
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
