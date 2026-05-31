from langgraph.graph import END, START, StateGraph
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.checkpoint.serde.jsonplus import JsonPlusSerializer

from app.agent.nodes import (
    build_response_node,
    call_llm_node,
    decide_retrieval_node,
    execute_tools_node,
    fallback_node,
    prepare_prompt_node,
    record_conversation_node,
    reset_turn_node,
    retrieve_knowledge_node,
    rewrite_retrieval_query_node,
    route_after_llm,
    route_after_retrieval_decision,
    route_after_tools,
)
from app.agent.state import AgentState
from app.schemas import AgentChatRequest, AgentChatResponse


def build_agent():
    """构建并编译 LangGraph Agent 工作流。"""
    agent_builder = StateGraph(AgentState)
    agent_builder.add_node("reset_turn", reset_turn_node)
    agent_builder.add_node("decide_retrieval", decide_retrieval_node)
    agent_builder.add_node("rewrite_retrieval_query", rewrite_retrieval_query_node)
    agent_builder.add_node("retrieve_knowledge", retrieve_knowledge_node)
    agent_builder.add_node("prepare_prompt", prepare_prompt_node)
    agent_builder.add_node("call_llm", call_llm_node)
    agent_builder.add_node("execute_tools", execute_tools_node)
    agent_builder.add_node("build_response", build_response_node)
    agent_builder.add_node("fallback", fallback_node)
    agent_builder.add_node("record_conversation", record_conversation_node)

    agent_builder.add_edge(START, "reset_turn")
    agent_builder.add_edge("reset_turn", "decide_retrieval")
    agent_builder.add_conditional_edges(
        "decide_retrieval",
        route_after_retrieval_decision,
        ["rewrite_retrieval_query", "prepare_prompt"],
    )
    agent_builder.add_edge("rewrite_retrieval_query", "retrieve_knowledge")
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
    agent_builder.add_edge("fallback", "record_conversation")
    agent_builder.add_edge("build_response", "record_conversation")
    agent_builder.add_edge("record_conversation", END)

    # 保证自定义的数据类型能够被检查点序列化器正确处理
    checkpoint_serializer = JsonPlusSerializer(
        allowed_msgpack_modules=[
            ("app.schemas", "AgentChatRequest"),
            ("app.schemas", "KnowledgeContextItem"),
        ],
    )
    checkpoint_saver = InMemorySaver(serde=checkpoint_serializer)
    return agent_builder.compile(checkpointer=checkpoint_saver)


agent = build_agent()


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """执行 LangGraph Agent 工作流。"""
    graph_config = {"configurable": {"thread_id": request.conversation_id}}
    response = agent.invoke({"request": request}, config=graph_config)
    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=response["answer"],
        steps=response["steps"],
        citations=response["citations"],
        ticket_suggested=response["ticket_suggested"],
    )
