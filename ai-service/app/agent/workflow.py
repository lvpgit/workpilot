import logging
import sys
from time import perf_counter

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph

from app.agent.checkpointer_factory import (
    CheckpointerContext,
    create_memory_checkpointer,
    open_configured_checkpointer,
    set_checkpointer_ready,
)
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
    summarize_messages_node,
)
from app.agent.state import AgentState
from app.config import config
from app.schemas import AgentChatRequest, AgentChatResponse

logger = logging.getLogger(__name__)


def build_agent(checkpointer: BaseCheckpointSaver | None = None):
    """构建并编译 LangGraph Agent 工作流。"""
    agent_builder = StateGraph(AgentState)
    agent_builder.add_node("reset_turn", reset_turn_node)
    agent_builder.add_node("decide_retrieval", decide_retrieval_node)
    agent_builder.add_node("rewrite_retrieval_query", rewrite_retrieval_query_node)
    agent_builder.add_node("retrieve_knowledge", retrieve_knowledge_node)
    agent_builder.add_node("prepare_prompt", prepare_prompt_node)
    agent_builder.add_node("summarize_messages", summarize_messages_node)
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
    agent_builder.add_edge("prepare_prompt", "summarize_messages")
    agent_builder.add_edge("summarize_messages", "call_llm")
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

    started_at = perf_counter()
    compiled_agent = agent_builder.compile(
        checkpointer=checkpointer if checkpointer is not None else create_memory_checkpointer(),
    )
    logger.info(
        "LangGraph Agent 编译完成，checkpointer=%s，耗时Ms=%.2f",
        type(compiled_agent.checkpointer).__name__,
        (perf_counter() - started_at) * 1000,
    )
    return compiled_agent


agent = build_agent()
_checkpointer_context: CheckpointerContext | None = None


def initialize_agent() -> None:
    """按配置初始化 checkpointer，并重新编译运行时 Agent。"""
    global agent, _checkpointer_context
    if _checkpointer_context is not None:
        return

    # 不直接使用with，是因为我们需要在应用生命周期内保持checkpointer的连接，而不是在with块结束时就关闭连接
    checkpointer_context = open_configured_checkpointer() #拿到上下文管理器（管理checkpoint对象的创建、销毁等）
    try:
        checkpointer = checkpointer_context.__enter__() # 通过__enter__方法获取checkpointer对象
    except Exception:
        set_checkpointer_ready(False)
        raise

    try:
        agent = build_agent(checkpointer=checkpointer)
    except Exception:
        checkpointer_context.__exit__(*sys.exc_info()) #异常退出，下文管理器，确保资源正确释放
        set_checkpointer_ready(False)
        raise

    _checkpointer_context = checkpointer_context
    set_checkpointer_ready(True)


def shutdown_agent() -> None:
    """关闭运行时 checkpointer 持有的连接。"""
    global _checkpointer_context
    if _checkpointer_context is None:
        return

    logger.info("LangGraph Agent 正在关闭运行时 checkpointer ...")
    try:
        _checkpointer_context.__exit__(None, None, None)
    finally:
        _checkpointer_context = None
        set_checkpointer_ready(False)


def run_agent(request: AgentChatRequest) -> AgentChatResponse:
    """执行 LangGraph Agent 工作流。"""
    if config.checkpointer_provider == "redis" and _checkpointer_context is None:
        raise RuntimeError("Redis checkpointer 尚未初始化")

    graph_config = {"configurable": {"thread_id": request.conversation_id}}
    response = agent.invoke({"request": request}, config=graph_config)
    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=response["answer"],
        steps=response["steps"],
        citations=response["citations"],
        ticket_suggested=response["ticket_suggested"],
    )


def delete_agent_checkpoint(conversation_id: str) -> None:
    """删除指定会话对应的 LangGraph checkpoint thread。"""
    normalized_conversation_id = conversation_id.strip()
    if not normalized_conversation_id:
        raise ValueError("conversation_id 不能为空")

    if config.checkpointer_provider == "redis" and _checkpointer_context is None:
        raise RuntimeError("Redis checkpointer 尚未初始化")

    checkpointer = getattr(agent, "checkpointer", None)
    if checkpointer is None or not hasattr(checkpointer, "delete_thread"):
        raise RuntimeError("当前 LangGraph checkpointer 不支持删除 thread")

    checkpointer.delete_thread(normalized_conversation_id)
    logger.info(
        "LangGraph checkpoint thread 删除完成，conversationId=%s",
        normalized_conversation_id,
    )
