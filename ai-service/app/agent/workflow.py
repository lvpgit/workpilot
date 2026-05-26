from app.schemas import AgentChatRequest, AgentChatResponse


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """Temporary deterministic workflow before real LangGraph nodes are wired."""
    lowered = request.message.lower()
    ticket_suggested = any(keyword in lowered for keyword in ["失败", "故障", "error", "failed", "异常"])

    steps = [
        "classify intent",
        "retrieve knowledge candidates",
        "evaluate whether tool calls are needed",
    ]

    if ticket_suggested:
        steps.append("suggest ticket escalation")

    answer = (
        "我已经收到问题。当前 MVP 版本先返回可解释的执行轨迹；"
        "下一步会接入真实 RAG 检索、工具调用和 LangGraph 状态机。"
    )

    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=answer,
        steps=steps,
        citations=["mock://knowledge/payment-troubleshooting"],
        ticket_suggested=ticket_suggested,
    )

