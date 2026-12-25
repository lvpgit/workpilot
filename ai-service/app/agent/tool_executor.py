import json
import logging
from typing import Any

from langchain_core.messages import ToolMessage
from langchain_core.tools import BaseTool

from app.agent.tool_context import current_tool_context
from app.tools import AGENT_TOOLS, TICKET_TOOLS

logger = logging.getLogger(__name__)

_TOOLS_BY_NAME = {tool.name: tool for tool in AGENT_TOOLS}
_APPROVAL_TOOLS = {"create_ticket", "update_ticket_status"}


def is_tool_allowed(name: str) -> bool:
    """按工具名检查本次执行的授权；没有委托或无法取到权限时不开放工单工具。"""
    if name not in _TOOLS_BY_NAME:
        return False
    if name not in TICKET_TOOLS:
        return True
    context = current_tool_context()
    return context is not None and name in (context.ticket_tools or ())


def list_tools() -> list[BaseTool]:
    """返回可供本轮路由和模型绑定的工具，不改动全局注册表。"""
    return [tool for tool in AGENT_TOOLS if is_tool_allowed(tool.name)]


def preflight_tool_calls(tool_calls: list[dict[str, Any]]) -> str | None:
    """检查本轮工具请求，写操作按最新权限预检；允许时返回 None，否则返回拒绝原因。"""
    for call in tool_calls:
        name = call.get("name", "")
        if not is_tool_allowed(name):
            context = current_tool_context()
            if name in TICKET_TOOLS and (context is None or context.ticket_tools is None):
                return "暂时无法核实工单操作权限，请稍后重试。本次未执行操作。"
            return "你当前没有使用该工具的权限，本次未执行操作。"
        if name not in _APPROVAL_TOOLS:
            continue

        # 一次人工确认只对应一个写操作，不允许同批其他调用随节点恢复而重放。
        if len(tool_calls) != 1:
            return "一次只能确认一项工单操作，请分开发起。本次未执行任何操作。"
        ticket_id = None
        if name == "update_ticket_status":
            ticket_id = (call.get("args") or {}).get("ticket_id")
            if type(ticket_id) is not int or ticket_id <= 0:
                return "请提供有效的工单编号，本次未修改工单。"

        context = current_tool_context()
        allowed = context.fetch_ticket_tools(ticket_id) if context else None
        if allowed is None:
            return "暂时无法核实工单操作权限，请稍后重试。本次未执行操作。"
        if name not in allowed:
            if ticket_id is not None:
                return "该工单不存在或你无权修改它的状态。本次未修改工单。"
            return "你当前没有创建工单的权限，本次未创建工单。"
    return None


def execute_tool_calls(tool_calls: list[dict[str, Any]]) -> list[ToolMessage]:
    """执行工具调用并只返回 ToolMessage，供旧的手写 LLM 工具循环复用。"""
    return [execute_tool_call(tool_call) for tool_call in tool_calls]


def execute_tool_call(tool_call: dict[str, Any]) -> ToolMessage:
    """执行单个工具调用，并将工具结果封装为 ToolMessage。"""
    return execute_tool_call_with_observation(tool_call)["message"]


def execute_tool_calls_with_observations(tool_calls: list[dict[str, Any]]) -> dict[str, Any]:
    """执行 tool_calls，返回工具消息、轨迹和可选的单次审批回执。"""
    results = [execute_tool_call_with_observation(tool_call) for tool_call in tool_calls]
    messages = [result["message"] for result in results]
    observations: list[str] = []
    for result in results:
        observations.extend(result["observations"])
    return {
        "messages": messages,
        "tool_observations": observations,
        "receipt": results[0].get("receipt") if len(results) == 1 else None,
    }


def execute_tool_call_with_observation(tool_call: dict[str, Any]) -> dict[str, Any]:
    """执行单个工具调用，并生成工具名、结果数量等观测信息。"""
    tool_name = tool_call.get("name")
    tool_call_id = tool_call.get("id")
    arguments = tool_call.get("args") or {}
    if not tool_name or not tool_call_id:
        raise ValueError("工具调用缺少 name 或 id")

    selected_tool = _TOOLS_BY_NAME.get(tool_name)
    if selected_tool is None:
        raise ValueError(f"不允许调用工具：{tool_name}")

    # 模型即使生成了未绑定的工具名，也不能绕开授权或直接调用节点式审批工具。
    if not is_tool_allowed(tool_name) or tool_name == "create_ticket":
        result = {"error_type": "permission_denied", "error": "当前无权直接执行该操作，未执行工具。"}
    else:
        logger.info("执行 Agent 工具，tool=%s", tool_name)
        result = selected_tool.invoke(arguments)
    tool_message = ToolMessage(
        content=json.dumps(result, ensure_ascii=False),
        tool_call_id=tool_call_id,
        name=tool_name,
    )
    observations = [f"tool_call={tool_name}"]
    # 仅受审批的写工具能提供业务回执，普通搜索结果不能控制最终回答。
    if tool_name in _APPROVAL_TOOLS and isinstance(result, dict) and result.get("outcome"):
        observations.append(f"tool_outcome={result['outcome']}")
        return {"message": tool_message, "observations": observations, "receipt": result.get("receipt")}
    observations.append(f"tool_result_count={_extract_result_count(result)}")
    return {"message": tool_message, "observations": observations}


def _extract_result_count(result: Any) -> int:
    """从工具返回值中提取结果数量，优先使用 count 字段，其次按列表长度估算。"""
    if isinstance(result, dict):
        count = result.get("count")
        if isinstance(count, int):
            return count
        tickets = result.get("tickets")
        if isinstance(tickets, list):
            return len(tickets)
        return 0
    if isinstance(result, list):
        return len(result)
    return 1 if result is not None else 0
