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
    return [execute_tool_call(tool_call) for tool_call in tool_calls]


def execute_tool_call(tool_call: dict[str, Any]) -> ToolMessage:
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
    return ToolMessage(
        content=json.dumps(result, ensure_ascii=False),
        tool_call_id=tool_call_id,
        name=tool_name,
    )
