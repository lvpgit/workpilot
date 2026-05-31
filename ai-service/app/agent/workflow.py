from langgraph.graph import END, START, StateGraph

from app.agent.nodes import (
    build_response_node,
    call_llm_node,
    decide_retrieval_node,
    execute_tools_node,
    fallback_node,
    prepare_prompt_node,
    retrieve_knowledge_node,
    route_after_llm,
    route_after_retrieval_decision,
    route_after_tools,
)
from app.agent.state import AgentState
from app.schemas import AgentChatRequest, AgentChatResponse


def build_agent():
    """构建并编译 LangGraph Agent 工作流。"""
    agent_builder = StateGraph(AgentState)
    agent_builder.add_node("decide_retrieval", decide_retrieval_node)
    agent_builder.add_node("retrieve_knowledge", retrieve_knowledge_node)
    agent_builder.add_node("prepare_prompt", prepare_prompt_node)
    agent_builder.add_node("call_llm", call_llm_node)
    agent_builder.add_node("execute_tools", execute_tools_node)
    agent_builder.add_node("build_response", build_response_node)
    agent_builder.add_node("fallback", fallback_node)

    agent_builder.add_edge(START, "decide_retrieval")
    agent_builder.add_conditional_edges(
        "decide_retrieval",
        route_after_retrieval_decision,
        ["retrieve_knowledge", "prepare_prompt"],
    )
    agent_builder.add_edge("retrieve_knowledge", "prepare_prompt")
    agent_builder.add_edge("prepare_prompt", "call_llm")
    agent_builder.add_conditional_edges(
        "call_llm",
        route_after_llm,
        ["execute_tools", "build_response", "fallback"],
    )
    agent_builder.add_conditional_edges(
        "execute_tools",
        route_after_tools,
        ["call_llm", "fallback"],
    )
    agent_builder.add_edge("fallback", END)
    agent_builder.add_edge("build_response", END)
    return agent_builder.compile()


agent = build_agent()


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """执行 LangGraph Agent 工作流。"""
    response = agent.invoke({"request": request})  # 返回的是自定义的state
    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=response["answer"],
        steps=response["steps"],
        citations=response["citations"],
        ticket_suggested=response["ticket_suggested"],
    )
