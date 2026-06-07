import json
import logging
from typing import Literal
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from pydantic import BaseModel, Field
from langchain_core.tools import tool

from app.config import config

logger = logging.getLogger(__name__)


class TicketRequest(BaseModel):
    """create_ticket 工具的入参定义，供 LLM 或人工确认后的执行节点传递结构化工单字段。"""

    title: str = Field(description="工单标题")
    description: str = Field(description="工单描述")
    priority: Literal["LOW", "MEDIUM", "HIGH", "URGENT"] = Field(
        description="优先级。必须是以下纯英文值之一：'HIGH'(高), 'MEDIUM'(中), 'LOW'(低), 'URGENT'(紧急)。"
    )


@tool("create_ticket", args_schema=TicketRequest)
def create_ticket(title: str, description: str, priority: str) -> dict:
    """通过 backend 内部写操作接口创建工单，并返回结构化创建结果。"""
    try:
        payload = _build_ticket_payload(title, description, priority)
        data = _create_ticket_in_backend(payload)
        ticket_id = data.get("id")
        # 工具返回结果是可以自定义的
        return {
            "created": True,
            "ticket_id": ticket_id,
            "ticket": {
                **payload,
                "id": ticket_id,
            },
        }
    except Exception as error:
        logger.exception("工单创建工具调用失败，异常类型=%s", type(error).__name__)
        return {
            "created": False,
            "ticket": _build_error_ticket_payload(title, description, priority),
            "error": str(error),
        }


def _build_ticket_payload(title: str, description: str, priority: str) -> dict[str, str]:
    """校验并归一化创建工单请求体，确保发送给 backend 的字段非空且优先级为英文枚举。"""
    normalized_title = title.strip()
    normalized_description = description.strip()
    normalized_priority = priority.strip().upper()
    if not normalized_title:
        raise ValueError("工单标题不能为空")
    if not normalized_description:
        raise ValueError("工单描述不能为空")
    if normalized_priority not in {"LOW", "MEDIUM", "HIGH", "URGENT"}:
        raise ValueError(f"不支持的工单优先级：{priority}")
    return {
        "title": normalized_title,
        "description": normalized_description,
        "priority": normalized_priority,
    }


def _build_error_ticket_payload(title: str, description: str, priority: str) -> dict[str, str]:
    """构造错误返回中的工单草稿字段，避免校验失败时丢失用户原始输入。"""
    return {
        "title": title.strip(),
        "description": description.strip(),
        "priority": priority.strip().upper(),
    }


def _create_ticket_in_backend(payload: dict[str, str]) -> dict:
    """调用 backend 内部 Agent 工具创建接口，并解析统一 ApiResponse 中的 data。"""
    base_url = config.backend_base_url.rstrip("/")
    request = Request(
        f"{base_url}/internal/agent-tools/tickets",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={
            "Accept": "application/json",
            "Content-Type": "application/json",
            "X-Internal-Agent-Token": config.agent_tool_internal_token,
        },
        method="POST",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            response_payload = json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"backend 工单创建失败，status={error.code}，body={body}") from error
    except URLError as error:
        raise RuntimeError(f"backend 工单创建连接失败：{error.reason}") from error

    if not response_payload.get("success"):
        raise RuntimeError(f"backend 工单创建失败：{response_payload.get('message') or '未知错误'}")

    data = response_payload.get("data")
    if not isinstance(data, dict):
        raise RuntimeError("backend 工单创建返回 data 不是对象")
    return data
