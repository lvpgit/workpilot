import json
import logging
from typing import Literal
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from pydantic import BaseModel, Field
from langchain_core.tools import tool

from app.config import config
from app.agent.tool_context import ticket_headers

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
    """用户要求新建工单且信息齐全时直接调用，自动弹出审批卡片，无需先用文字询问确认。审批通过后才创建。"""
    try:
        payload = _build_ticket_payload(title, description, priority)
        backend_result = _create_ticket_in_backend(payload)
        if not backend_result["ok"]:
            return _build_create_failure_result(payload, backend_result)

        data = backend_result["data"]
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
    except ValueError as error:
        return {
            "created": False,
            "ticket": _build_error_ticket_payload(title, description, priority),
            "error_type": "validation_error",
            "error": str(error),
        }
    except Exception as error:
        logger.exception("工单创建工具发生未预期异常，异常类型=%s", type(error).__name__)
        return {
            "created": False,
            "ticket": _build_error_ticket_payload(title, description, priority),
            "error_type": type(error).__name__,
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
    """调用 backend 内部 Agent 工具创建接口，并以 ok/data/error 结构返回解析结果。"""
    base_url = config.backend_base_url.rstrip("/")
    request = Request(
        f"{base_url}/internal/agent-tools/tickets",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={
            "Accept": "application/json",
            "Content-Type": "application/json",
            **ticket_headers(config.agent_tool_internal_token),
        },
        method="POST",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            response_payload = json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        logger.warning("backend 工单创建 HTTP 失败，status=%s，body=%s", error.code, body)
        return _build_backend_failure_result("http_error", body, error.code)
    except URLError as error:
        logger.warning("backend 工单创建连接失败，reason=%s", error.reason)
        return _build_backend_failure_result("connection_error", str(error.reason))

    if not response_payload.get("success"):
        message = response_payload.get("message") or "未知错误"
        logger.warning("backend 工单创建业务失败，message=%s", message)
        return _build_backend_failure_result("backend_error", message)

    data = response_payload.get("data")
    if not isinstance(data, dict):
        return _build_backend_failure_result("invalid_response", "backend 工单创建返回 data 不是对象")
    return {"ok": True, "data": data}


def _build_backend_failure_result(error_type: str, message: str, status_code: int | None = None) -> dict:
    """构造 backend 调用失败结果，供工具函数转换为结构化 ToolMessage 内容。"""
    result = {
        "ok": False,
        "error_type": error_type,
        "error": message,
    }
    if status_code is not None:
        result["status_code"] = status_code
    return result


def _build_create_failure_result(ticket: dict[str, str], backend_result: dict) -> dict:
    """构造创建工单失败的工具返回值，让 Agent 能继续解释失败原因。"""
    result = {
        "created": False,
        "ticket": ticket,
        "error_type": backend_result.get("error_type", "backend_error"),
        "error": backend_result.get("error", "工单创建失败"),
    }
    if "status_code" in backend_result:
        result["status_code"] = backend_result["status_code"]
    return result
