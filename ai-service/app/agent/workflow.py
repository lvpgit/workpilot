import logging
import sys
from collections.abc import Iterator
from time import perf_counter
from typing import Any

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command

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
    retrieve_multimodal_assets_node,
    retrieve_knowledge_node,
    route_after_knowledge_retrieval,
    rewrite_retrieval_query_node,
    route_after_llm,
    route_after_query_rewrite,
    route_after_retrieval_decision,
    route_after_tools,
    summarize_messages_node,
    human_approval_node,
    execute_approved_action_node,
)
from app.agent.state import AgentState
from app.agent.tool_context import ToolContext
from app.config import config
from app.schemas import AgentChatRequest, AgentChatResponse, AgentResumeRequest

logger = logging.getLogger(__name__)

STREAM_STEP_LABELS = {
    "reset_turn": "初始化本轮状态",
    "decide_retrieval": "判断本轮需要的信息来源",
    "rewrite_retrieval_query": "准备检索问题",
    "retrieve_knowledge": "检索知识库",
    "retrieve_multimodal_assets": "检索历史视觉资源",
    "prepare_prompt": "准备模型输入",
    "summarize_messages": "压缩较早对话上下文",
    "call_llm": "生成回答",
    "human_approval": "等待人工确认",
    "execute_approved_action": "执行已确认操作",
    "execute_tools": "执行工具调用",
    "build_response": "整理 Agent 响应",
    "fallback": "生成降级回答",
    "record_conversation": "记录本轮对话",
}


def build_agent(checkpointer: BaseCheckpointSaver | None = None):
    """构建并编译 LangGraph Agent 工作流。"""
    agent_builder = StateGraph(AgentState, context_schema=ToolContext)
    agent_builder.add_node("reset_turn", reset_turn_node)
    agent_builder.add_node("decide_retrieval", decide_retrieval_node)
    agent_builder.add_node("rewrite_retrieval_query", rewrite_retrieval_query_node)
    agent_builder.add_node("retrieve_knowledge", retrieve_knowledge_node)
    agent_builder.add_node("retrieve_multimodal_assets", retrieve_multimodal_assets_node)
    agent_builder.add_node("prepare_prompt", prepare_prompt_node)
    agent_builder.add_node("summarize_messages", summarize_messages_node)
    agent_builder.add_node("call_llm", call_llm_node)
    agent_builder.add_node("execute_tools", execute_tools_node)
    agent_builder.add_node("build_response", build_response_node)
    agent_builder.add_node("fallback", fallback_node)
    agent_builder.add_node("record_conversation", record_conversation_node)
    agent_builder.add_node("human_approval", human_approval_node)
    agent_builder.add_node("execute_approved_action", execute_approved_action_node)

    agent_builder.add_edge(START, "reset_turn")
    agent_builder.add_edge("reset_turn", "decide_retrieval")
    agent_builder.add_conditional_edges(
        "decide_retrieval",
        route_after_retrieval_decision,
        ["rewrite_retrieval_query", "prepare_prompt"],
    )
    agent_builder.add_conditional_edges(
        "rewrite_retrieval_query",
        route_after_query_rewrite,
        ["retrieve_knowledge", "retrieve_multimodal_assets", "prepare_prompt"],
    )
    agent_builder.add_conditional_edges(
        "retrieve_knowledge",
        route_after_knowledge_retrieval,
        ["retrieve_multimodal_assets", "prepare_prompt"],
    )
    agent_builder.add_edge("retrieve_multimodal_assets", "prepare_prompt")
    agent_builder.add_edge("prepare_prompt", "summarize_messages")
    agent_builder.add_edge("summarize_messages", "call_llm")
    agent_builder.add_conditional_edges(
        "call_llm",
        route_after_llm,
        ["human_approval", "execute_tools", "build_response", "fallback"],
    )
    agent_builder.add_edge("human_approval", "execute_approved_action")
    agent_builder.add_edge("execute_approved_action", "call_llm")
    agent_builder.add_conditional_edges(
        "execute_tools",
        route_after_tools,
        ["call_llm", "build_response", "fallback"],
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


def run_agent(request: AgentChatRequest, context: ToolContext | None = None) -> AgentChatResponse:
    """执行 LangGraph Agent 工作流。"""
    if config.checkpointer_provider == "redis" and _checkpointer_context is None:
        raise RuntimeError("Redis checkpointer 尚未初始化")

    graph_config = {"configurable": {"thread_id": request.conversation_id}}
    response = agent.invoke({
        "request": request,
        "stream_answer_enabled": False,
    }, config=graph_config, context=context)
    return AgentChatResponse(
        conversation_id=request.conversation_id,
        answer=response["answer"],
        steps=response["steps"],
        citations=response["citations"],
        ticket_suggested=response["ticket_suggested"],
    )


def _extract_stream_mode(chunk: Any) -> str | None:
    """从 LangGraph stream 输出中提取当前数据所属的 stream mode。"""
    if isinstance(chunk, tuple) and len(chunk) == 2 and isinstance(chunk[0], str):
        return chunk[0]
    if isinstance(chunk, dict) and isinstance(chunk.get("type"), str):
        return chunk["type"]
    return None


def _extract_stream_data(chunk: Any) -> Any:
    """从 LangGraph stream 输出中提取实际数据载荷。"""
    if isinstance(chunk, tuple) and len(chunk) == 2 and isinstance(chunk[0], str):
        return chunk[1]
    if isinstance(chunk, dict) and "data" in chunk:
        return chunk["data"]
    return chunk


def _extract_message_delta(data: Any) -> tuple[str | None, str]:
    """从 messages stream 数据中提取节点名和文本增量。"""
    if not isinstance(data, tuple) or len(data) != 2:
        return None, ""

    message_chunk, metadata = data
    node_name = metadata.get("langgraph_node") if isinstance(metadata, dict) else None
    content = getattr(message_chunk, "content", "")
    if isinstance(content, str):
        return node_name, content
    if isinstance(content, list):
        text_parts = [
            part.get("text", "")
            for part in content
            if isinstance(part, dict) and isinstance(part.get("text"), str)
        ]
        return node_name, "".join(text_parts)
    return node_name, ""


def _collect_final_payload(final_payload: dict[str, Any], update: Any) -> None:
    """从 updates stream 的节点更新中收集最终响应字段。"""
    if not isinstance(update, dict):
        return

    for field_name in ("answer", "steps", "citations", "ticket_suggested"):
        if field_name in update:
            final_payload[field_name] = update[field_name]


def _extract_interrupt_value(interrupt_obj: Any) -> Any:
    """从 LangGraph Interrupt 对象或兼容字典中提取中断业务载荷。"""
    if isinstance(interrupt_obj, dict) and "value" in interrupt_obj:
        return interrupt_obj["value"]
    return getattr(interrupt_obj, "value", interrupt_obj)


def _extract_interrupt_id(interrupt_obj: Any) -> str | None:
    """从 LangGraph Interrupt 对象或兼容字典中提取中断 ID。"""
    interrupt_id = interrupt_obj.get("id") if isinstance(interrupt_obj, dict) else getattr(interrupt_obj, "id", None)
    return interrupt_id if isinstance(interrupt_id, str) and interrupt_id else None


def _build_human_interrupt_event(
    conversation_id: str,
    interrupt_value: Any,
    interrupt_id: str | None,
) -> dict[str, Any]:
    """将 LangGraph interrupt 载荷转换为前端可直接消费的人工确认事件。"""
    event: dict[str, Any] = {
        "type": "human_interrupt",
        "conversation_id": conversation_id,
    }
    if interrupt_id:
        event["interrupt_id"] = interrupt_id

    if not isinstance(interrupt_value, dict):
        event["payload"] = interrupt_value
        return event

    payload = interrupt_value.get("payload", {})
    allowed_decisions = interrupt_value.get("allowedDecisions") or interrupt_value.get("allowed_decisions")
    event.update({
        "actionType": interrupt_value.get("actionType") or interrupt_value.get("action_type"),
        "toolCallId": interrupt_value.get("toolCallId") or interrupt_value.get("tool_call_id"),
        "message": interrupt_value.get("message"),
        "payload": payload,
    })
    if isinstance(allowed_decisions, list):
        event["allowedDecisions"] = allowed_decisions
    return event


def _extract_interrupt_event(conversation_id: str, data: Any) -> dict[str, Any] | None:
    """从 updates stream 数据中识别 LangGraph interrupt 并构建 SSE 事件。"""
    if not isinstance(data, dict) or "__interrupt__" not in data:
        return None

    interrupts = data.get("__interrupt__")
    if isinstance(interrupts, (list, tuple)) and interrupts:
        interrupt_obj = interrupts[0]
    else:
        interrupt_obj = interrupts
    # interrupt_obj中存着调用interrupt的参数
    interrupt_value = _extract_interrupt_value(interrupt_obj)
    interrupt_id = _extract_interrupt_id(interrupt_obj)
    return _build_human_interrupt_event(conversation_id, interrupt_value, interrupt_id)


def _extract_step_observations(node: str, update: Any) -> list[str]:
    """按节点名 node 提取增量 update 中可公开的路由标签或工具观测，返回 SSE 步骤列表。"""
    if not isinstance(update, dict):
        return []

    # 审批暂停时还没有最终 steps，只推送路由标签，不暴露原始材料、参数或委托凭据。
    if node == "decide_retrieval":
        fields = ("source_route", "retrieval_route", "route_origin", "tool_hint")
        return [f"{key}={update[key]}" for key in fields if update.get(key)]

    observations = update.get("tool_observations")
    if not isinstance(observations, list):
        return []
    return [item for item in observations if isinstance(item, str) and item.strip()]


def _build_completed_stream_event(
    conversation_id: str,
    answer_parts: list[str],
    final_payload: dict[str, Any],
) -> dict[str, Any]:
    """根据流式增量和最终节点状态构建 completed 事件。"""
    answer = final_payload.get("answer") or "".join(answer_parts)
    return {
        "type": "completed",
        "conversation_id": conversation_id,
        "answer": answer,
        "steps": final_payload.get("steps", []),
        "citations": final_payload.get("citations", []),
        "ticket_suggested": bool(final_payload.get("ticket_suggested", False)),
    }


def _run_agent_stream_events(
    conversation_id: str,
    stream_input: Any,
    context: ToolContext | None,
) -> Iterator[dict[str, Any]]:
    """执行 LangGraph stream，并统一转换为前端 SSE 事件字典。"""
    if config.checkpointer_provider == "redis" and _checkpointer_context is None:
        raise RuntimeError("Redis checkpointer 尚未初始化")

    graph_config = {"configurable": {"thread_id": conversation_id}}
    answer_parts: list[str] = []
    final_payload: dict[str, Any] = {}

    try:
        for chunk in agent.stream(
            stream_input,
            config=graph_config,
            # 凭据只属于这次执行，不能放进会被 checkpoint 保存的 AgentState。
            context=context,
            stream_mode=["updates", "custom"],
        ):
            stream_mode = _extract_stream_mode(chunk)
            data = _extract_stream_data(chunk)

            if stream_mode == "updates" and isinstance(data, dict):
                interrupt_event = _extract_interrupt_event(conversation_id, data)
                if interrupt_event is not None:
                    yield interrupt_event
                    return

                for node_name, node_update in data.items():
                    if node_name in STREAM_STEP_LABELS:
                        yield {
                            "type": "step",
                            "conversation_id": conversation_id,
                            "node": node_name,
                            "message": STREAM_STEP_LABELS[node_name],
                        }
                    for observation in _extract_step_observations(node_name, node_update):
                        yield {
                            "type": "step",
                            "conversation_id": conversation_id,
                            "node": node_name,
                            "message": observation,
                        }
                    _collect_final_payload(final_payload, node_update)
                continue

            if stream_mode == "custom" and isinstance(data, dict):
                if data.get("type") == "answer_delta":
                    content = data.get("delta", "")
                    if not isinstance(content, str) or not content:
                        continue
                    answer_parts.append(content)
                    yield {
                        "type": "answer_delta",
                        "conversation_id": conversation_id,
                        "delta": content,
                    }

        yield _build_completed_stream_event(conversation_id, answer_parts, final_payload)
    except Exception as error:
        logger.exception("LangGraph Agent 流式执行失败，conversationId=%s", conversation_id)
        yield {
            "type": "failed",
            "conversation_id": conversation_id,
            "error": type(error).__name__,
            "message": str(error),
        }


def run_agent_stream(request: AgentChatRequest, context: ToolContext | None = None) -> Iterator[dict[str, Any]]:
    """以事件流形式执行首轮 Agent 请求，并输出步骤、回答增量和最终结果。"""
    yield from _run_agent_stream_events(
        request.conversation_id,
        {
            "request": request,
            "stream_answer_enabled": True,
        },
        context,
    )


def run_agent_resume_stream(request: AgentResumeRequest, context: ToolContext | None = None) -> Iterator[dict[str, Any]]:
    """根据前端人工审批结果恢复 LangGraph Agent，并继续输出流式事件。"""
    yield from _run_agent_stream_events(
        request.conversation_id,
        Command(resume=request.resume),  #request.resume中存着前端人工审批结果,此时graph继续从中断节点恢复执行，
        context,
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
