import json
import logging
from typing import Any

from langchain_core.messages import ToolMessage
from langchain_core.tools import BaseTool

from app.tools import AGENT_TOOLS

logger = logging.getLogger(__name__)

_TOOLS_BY_NAME = {tool.name: tool for tool in AGENT_TOOLS}

"""
文件描述：工具执行器、
作用：
    执行工具调用，将工具调用结果封装为 ToolMessage 返回给 LLM。
"""

def list_tools() -> list[BaseTool]:
    """返回所有工具列表"""
    return list(AGENT_TOOLS)


def execute_tool_calls(tool_calls: list[dict[str, Any]]) -> list[ToolMessage]:
    """执行工具调用并只返回 ToolMessage，供旧的手写 LLM 工具循环复用。"""
    return [execute_tool_call(tool_call) for tool_call in tool_calls]


def execute_tool_call(tool_call: dict[str, Any]) -> ToolMessage:
    """执行单个工具调用，并将工具结果封装为 ToolMessage。"""
    return execute_tool_call_with_observation(tool_call)["message"]


def execute_tool_calls_with_observations(tool_calls: list[dict[str, Any]]) -> dict[str, list]:
    """执行工具调用，同时返回 ToolMessage 和前端 steps 可展示的观测信息。"""
    results = [execute_tool_call_with_observation(tool_call) for tool_call in tool_calls]
    messages = [result["message"] for result in results]
    observations: list[str] = []
    for result in results:
        observations.extend(result["observations"])
    return {
        "messages": messages,
        "tool_observations": observations,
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

    logger.info("执行 Agent 工具，tool=%s", tool_name)
    result = selected_tool.invoke(arguments)  #@tool装饰器，因此直接调用 invoke 方法执行工具逻辑
    tool_message = ToolMessage(
        content=json.dumps(result, ensure_ascii=False),
        tool_call_id=tool_call_id,
        name=tool_name,
    )
    return {
        "message": tool_message,
        "observations": [
            f"tool_call={tool_name}",
            f"tool_result_count={_extract_result_count(result)}",
        ],
    }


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
