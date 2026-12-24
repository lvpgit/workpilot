import json
import logging
from typing import Literal, Optional
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from langchain_core.tools import tool
from pydantic import BaseModel, Field

from app.config import config
from app.agent.tool_context import ticket_headers

logger = logging.getLogger(__name__)


class SearchTicketsInput(BaseModel):
    """search_tickets 工具的入参定义，供 LLM 生成结构化工具调用参数。"""

    ticket_id: Optional[int] = Field(default=None, description="工单 ID，精确匹配。")
    keyword: Optional[str] = Field(default=None, description="搜索关键词，可匹配工单标题或描述。")
    status: Optional[Literal["OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED"]] = Field(
        default=None,
        description=(
            "工单状态。必须是以下纯英文值之一："
            "'OPEN'(待处理/未分配), 'IN_PROGRESS'(处理中), "
            "'RESOLVED'(已解决), 'CLOSED'(已关闭)。如果用户输入中文，请转换为对应英文代码。"
        ),
    )
    priority: Optional[Literal["HIGH", "MEDIUM", "LOW", "URGENT"]] = Field(
        default=None,
        description="优先级。必须是以下纯英文值之一：'HIGH'(高), 'MEDIUM'(中), 'LOW'(低), 'URGENT'(紧急)。",
    )
    limit: int = Field(default=10, ge=1, description="返回的工单数量限制，默认 10，超过 50 时会自动按 50 查询。")


@tool("search_tickets", args_schema=SearchTicketsInput)
def search_tickets(
    ticket_id: Optional[int] = None,
    keyword: Optional[str] = None,
    status: Optional[str] = None,
    priority: Optional[str] = None,
    limit: int = 10,
) -> dict:
    """通过 backend 内部只读接口搜索工单，返回匹配工单列表。"""
    filters = _build_filters(ticket_id, keyword, status, priority, limit)
    try:
        backend_result = _fetch_tickets_from_backend(filters)
        if not backend_result["ok"]:
            return _build_search_failure_result(filters, backend_result)

        tickets = backend_result["data"]
        logger.info("工单搜索工具返回结果，%s",tickets)
        return {
            "tickets": tickets,
            "count": len(tickets),
            "filters": filters,
        }
    except Exception as error:
        logger.exception("工单搜索工具发生未预期异常，异常类型=%s", type(error).__name__)
        return {
            "tickets": [],
            "count": 0,
            "filters": filters,
            "error_type": type(error).__name__,
            "error": str(error),
        }


def _build_filters(ticket_id: Optional[int], keyword: Optional[str], status: Optional[str], priority: Optional[str], limit: int) -> dict:
    """归一化工具参数，只向 backend 发送有意义的过滤条件。"""
    filters: dict[str, str | int] = {"limit": max(1, min(limit or 10, 50))}
    if ticket_id is not None:
        filters["ticket_id"] = ticket_id
    if keyword and keyword.strip():
        filters["keyword"] = keyword.strip()
    if status and status.strip():
        filters["status"] = status.strip().upper()
    if priority and priority.strip():
        filters["priority"] = priority.strip().upper()
    return filters


def _fetch_tickets_from_backend(filters: dict) -> dict:
    """调用 backend 内部 Agent 工具接口，并以 ok/data/error 结构返回解析结果。"""
    base_url = config.backend_base_url.rstrip("/")
    url = f"{base_url}/internal/agent-tools/tickets/search?{urlencode(filters)}"
    request = Request(
        url,
        headers={
            "Accept": "application/json",
            **ticket_headers(config.agent_tool_internal_token),
        },
        method="GET",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            payload = json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        logger.warning("backend 工单查询 HTTP 失败，status=%s，body=%s", error.code, body)
        return _build_backend_failure_result("http_error", body, error.code)
    except URLError as error:
        logger.warning("backend 工单查询连接失败，reason=%s", error.reason)
        return _build_backend_failure_result("connection_error", str(error.reason))

    if not payload.get("success"):
        message = payload.get("message") or "未知错误"
        logger.warning("backend 工单查询业务失败，message=%s", message)
        return _build_backend_failure_result("backend_error", message)

    data = payload.get("data") or []
    if not isinstance(data, list):
        return _build_backend_failure_result("invalid_response", "backend 工单查询返回 data 不是列表")
    return {"ok": True, "data": data}


def _build_backend_failure_result(error_type: str, message: str, status_code: int | None = None) -> dict:
    """构造 backend 调用失败结果，供搜索工具转换为结构化返回。"""
    result = {
        "ok": False,
        "error_type": error_type,
        "error": message,
    }
    if status_code is not None:
        result["status_code"] = status_code
    return result


def _build_search_failure_result(filters: dict, backend_result: dict) -> dict:
    """构造搜索失败的工具返回值，让 Agent 能基于失败原因继续回答。"""
    result = {
        "tickets": [],
        "count": 0,
        "filters": filters,
        "error_type": backend_result.get("error_type", "backend_error"),
        "error": backend_result.get("error", "工单查询失败"),
    }
    if "status_code" in backend_result:
        result["status_code"] = backend_result["status_code"]
    return result
