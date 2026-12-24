import json
import logging
from typing import Literal
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from langchain_core.tools import tool
from langgraph.types import interrupt
from pydantic import BaseModel, Field

from app.config import config
from app.agent.tool_context import ticket_headers

logger = logging.getLogger(__name__)


class TicketStatusUpdateRequest(BaseModel):
    """update_ticket_status 工具的入参定义，供 LLM 或人工确认后的执行节点传递结构化工单状态更新字段。"""

    ticket_id: int = Field(description="工单 ID")
    status: Literal["OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"] = Field(
        description="新的工单状态。必须是以下纯英文值之一：'OPEN'(打开/待处理), 'IN_PROGRESS'(处理中), 'RESOLVED'(已解决), 'CLOSED'(已关闭)。"
    )


@tool("update_ticket_status", args_schema=TicketStatusUpdateRequest)
def update_ticket_status(ticket_id: int, status: str) -> dict:
    """在人工确认后调用 backend 内部接口修改工单状态，并返回结构化更新结果。"""
    try:
        action_payload = _build_ticket_status_update_payload(ticket_id, status)
    except ValueError as error:
        return _build_update_failure_result(ticket_id, status, "validation_error", str(error))

    interrupt_payload = {
        "actionType": "update_ticket_status",
        "message": "是否确认修改工单状态？",
        "payload": action_payload,
        "allowedDecisions": ["approve", "reject", "edit"],
    }

    decision = interrupt(interrupt_payload)

    if not isinstance(decision, dict):
        return _build_update_failure_result(ticket_id, status, "invalid_resume", "人工确认结果不是对象")

    decision_type = decision.get("type")
    if decision_type == "reject":
        return {"updated": False, "cancelled": True, "reason": decision.get("reason")}
    if decision_type not in {"approve", "edit"}:
        return _build_update_failure_result(ticket_id, status, "invalid_resume", f"不支持的人工确认结果：{decision_type}")

    # 请求后端的参数
    try:
        payload = _resolve_approved_update_payload(action_payload, decision)
    except (TypeError, ValueError) as error:
        return _build_update_failure_result(ticket_id, status, "validation_error", str(error))

    try:
        return _update_ticket_status_in_backend(payload)
    except Exception as error:
        logger.exception("工单状态更新工具发生未预期异常，异常类型=%s", type(error).__name__)
        return _build_update_failure_result(
            payload.get("ticket_id"),
            payload.get("status"),
            type(error).__name__,
            str(error),
        )


def _build_ticket_status_update_payload(ticket_id: int, status: str) -> dict:
    """校验并归一化工单状态更新参数，供 interrupt 展示和后端写接口复用。"""
    if ticket_id <= 0:
        raise ValueError(f"工单 ID 必须大于 0：{ticket_id}")
    normalized_status = status.upper().strip()
    if normalized_status not in {"OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"}:
        raise ValueError(f"不支持的工单状态：{status}")
    return {
        "ticket_id": ticket_id,
        "status": normalized_status,
    }


def _resolve_approved_update_payload(origin_payload: dict, decision: dict) -> dict:
    """根据人工确认结果选择最终执行 payload，edit 时使用前端编辑后的字段。"""
    if decision.get("type") != "edit":
        return origin_payload

    edited_payload = decision.get("payload")
    if not isinstance(edited_payload, dict):
        return origin_payload

    return _build_ticket_status_update_payload(
        int(edited_payload.get("ticket_id", origin_payload["ticket_id"])),
        str(edited_payload.get("status", origin_payload["status"])),
    )


def _update_ticket_status_in_backend(payload: dict) -> dict:
    """调用 backend 内部接口执行工单状态更新，返回更新结果。"""
    base_url = config.backend_base_url.rstrip("/")
    ticket_id = payload.get("ticket_id")
    status = str(payload.get("status") or "").upper().strip()
    url = f"{base_url}/internal/agent-tools/tickets/{ticket_id}/status"
    request = Request(
        url,
        data=json.dumps({"status": status}, ensure_ascii=False).encode("utf-8"),
        headers={
            "Accept": "application/json",
            "Content-Type": "application/json",
            **ticket_headers(config.agent_tool_internal_token),
        },
        method="PATCH",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            response_payload = json.loads(response.read().decode("utf-8"))
    except json.JSONDecodeError as error:
        logger.warning("backend 工单修改返回非 JSON 响应，error=%s", error)
        return _build_update_failure_result(ticket_id, status, "invalid_response", "backend 工单状态更新返回非 JSON 响应")
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        logger.warning("backend 工单修改 HTTP 失败，status=%s，body=%s", error.code, body)
        return _build_update_failure_result(ticket_id, status, "http_error", body, error.code)
    except URLError as error:
        logger.warning("backend 工单修改连接失败，reason=%s", error.reason)
        return _build_update_failure_result(ticket_id, status, "connection_error", str(error.reason))

    if not response_payload.get("success"):
        message = response_payload.get("message") or "未知错误"
        logger.warning("backend 工单修改业务失败，message=%s", message)
        return _build_update_failure_result(ticket_id, status, "backend_error", message)

    data = response_payload.get("data")
    if not isinstance(data, dict):
        return _build_update_failure_result(ticket_id, status, "invalid_response", "backend 工单状态更新返回 data 不是对象")

    return {
        "updated": True,
        "cancelled": False,
        "ticket": data,
        "reason": response_payload.get("message") or "工单状态更新成功",
    }


def _build_update_failure_result(
    ticket_id: object,
    status: object,
    error_type: str,
    message: str,
    status_code: int | None = None,
) -> dict:
    """构造工单状态更新失败结果，避免工具异常阻断 Agent 后续回答。"""
    result = {
        "updated": False,
        "cancelled": False,
        "ticket_id": ticket_id,
        "status": status,
        "error_type": error_type,
        "error": message,
    }
    if status_code is not None:
        result["status_code"] = status_code
    return result
