from app.schemas import AgentChatRequest, AgentChatResponse
from urllib.parse import urlencode


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """Temporary deterministic workflow before real LangGraph nodes are wired."""
    lowered = request.message.lower()
    ticket_suggested = any(keyword in lowered for keyword in ["失败", "故障", "error", "failed", "异常"])
    knowledge_context = request.knowledge_context

    steps = [
        "classify intent",
        "retrieve knowledge candidates",
        "evaluate whether tool calls are needed",
    ]

    if ticket_suggested:
        steps.append("suggest ticket escalation")

    if knowledge_context:
        top_context = knowledge_context[0]
        preview = top_context.content.strip().replace("\n", " ")
        if len(preview) > 180:
            preview = preview[:180] + "..."
        answer = (
            "我已经检索到相关知识片段，并基于当前最相关内容给出初步判断："
            f"{preview}"
        )
        citations = [
            format_citation(item)
            for item in knowledge_context
        ]
    else:
        answer = (
            "我已经收到问题。当前 MVP 版本先返回可解释的执行轨迹；"
            "下一步会接入真实 RAG 检索、工具调用和 LangGraph 状态机。"
        )
        citations = ["mock://knowledge/payment-troubleshooting"]

    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=answer,
        steps=steps,
        citations=citations,
        ticket_suggested=ticket_suggested,
    )


def format_score(score: float | None) -> str:
    if score is None:
        return "unknown"
    return f"{score:.4f}"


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
