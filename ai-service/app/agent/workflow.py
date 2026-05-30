import logging
from urllib.parse import urlencode

from app.agent.llm_client import answer
from app.observability import record_llm_fallback
from app.rag.retrieval import retrieve_knowledge
from app.schemas import AgentChatRequest, AgentChatResponse, KnowledgeContextItem

logger = logging.getLogger(__name__)


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """Temporary deterministic workflow before real LangGraph nodes are wired."""
    lowered = request.message.lower()
    ticket_suggested = any(keyword in lowered for keyword in ["失败", "故障", "error", "failed", "异常"])
    knowledge_context = get_knowledge_context(request)

    steps = [
        "识别用户意图",
        "检索企业知识库",
        "基于知识片段生成回答",
        "判断是否需要人工介入",
    ]

    if ticket_suggested:
        steps.append("建议转人工处理")

    if knowledge_context:
        generated_answer = generate_answer(request.message, knowledge_context)
        citations = [
            format_citation(item)
            for item in knowledge_context
        ]
    else:
        generated_answer = (
            "当前知识库中没有检索到足够相关的内容，"
            "暂时无法基于企业内部知识给出可靠答案。"
        )
        citations = []

    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=generated_answer,
        steps=steps,
        citations=citations,
        ticket_suggested=ticket_suggested,
    )


def format_score(score: float | None) -> str:
    if score is None:
        return "unknown"
    return f"{score:.4f}"


def get_knowledge_context(request: AgentChatRequest) -> list[KnowledgeContextItem]:
    # 后端携带优先使用后端的知识上下文
    if request.knowledge_context:
        return request.knowledge_context
    # 没有携带时自己检索
    try:
        logger.info("ai-service 自动检索知识上下文")
        return retrieve_knowledge(request.message)
    except Exception as error:
        logger.exception("ai-service 知识库检索失败，本次对话不携带知识上下文，异常类型=%s", type(error).__name__)
        return []


def generate_answer(message: str, knowledge_context: list[KnowledgeContextItem]) -> str:
    try:
        return answer(message, knowledge_context)
    except Exception as error:
        record_llm_fallback()
        logger.exception("LLM 调用失败，使用知识片段回退回答，异常类型=%s", type(error).__name__)
        top_context = knowledge_context[0]
        preview = top_context.content.strip().replace("\n", " ")
        if len(preview) > 180:
            preview = preview[:180] + "..."
        return (
            "LLM 服务暂时不可用。我已经检索到相关知识片段，"
            f"当前最相关内容为：{preview}"
        )


def format_citation(item) -> str:
    preview = item.content.strip().replace("\n", " ")
    if len(preview) > 120:
        preview = preview[:120] + "..."
    query = urlencode({
        "score": format_score(item.score),
        "title": item.document_title or "",
        "fileName": item.file_name or "",
        "preview": preview,
    })
    return f"knowledge://document/{item.document_id}/chunk/{item.chunk_id}?{query}"
