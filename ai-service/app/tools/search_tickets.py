import json
import logging
from typing import Literal, Optional
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from langchain_core.tools import tool
from pydantic import BaseModel, Field

from app.config import config

logger = logging.getLogger(__name__)


class SearchTicketsInput(BaseModel):
    """search_tickets 工具的入参定义，供 LLM 生成结构化工具调用参数。"""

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
    keyword: Optional[str] = None,
    status: Optional[str] = None,
    priority: Optional[str] = None,
    limit: int = 10,
) -> dict:
    """通过 backend 内部只读接口搜索工单，返回匹配工单列表。"""
    filters = _build_filters(keyword, status, priority, limit)
    try:
        tickets = _fetch_tickets_from_backend(filters)
        return {
            "tickets": tickets,
            "count": len(tickets),
            "filters": filters,
        }
    except Exception as error:
        logger.exception("工单搜索工具调用失败，异常类型=%s", type(error).__name__)
        return {
            "tickets": [],
            "count": 0,
            "filters": filters,
            "error": str(error),
        }


def _build_filters(keyword: Optional[str], status: Optional[str], priority: Optional[str], limit: int) -> dict:
    """归一化工具参数，只向 backend 发送有意义的过滤条件。"""
    filters: dict[str, str | int] = {"limit": max(1, min(limit or 10, 50))}
    if keyword and keyword.strip():
        filters["keyword"] = keyword.strip()
    if status and status.strip():
        filters["status"] = status.strip().upper()
    if priority and priority.strip():
        filters["priority"] = priority.strip().upper()
    return filters


def _fetch_tickets_from_backend(filters: dict) -> list[dict]:
    """调用 backend 内部 Agent 工具接口，并解析统一 ApiResponse 结构。"""
    base_url = config.backend_base_url.rstrip("/")
    url = f"{base_url}/internal/agent-tools/tickets/search?{urlencode(filters)}"
    request = Request(
        url,
        headers={
            "Accept": "application/json",
            "X-Internal-Agent-Token": config.agent_tool_internal_token,
        },
        method="GET",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            payload = json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"backend 工单查询失败，status={error.code}，body={body}") from error
    except URLError as error:
        raise RuntimeError(f"backend 工单查询连接失败：{error.reason}") from error

    if not payload.get("success"):
        raise RuntimeError(f"backend 工单查询失败：{payload.get('message') or '未知错误'}")

    data = payload.get("data") or []
    if not isinstance(data, list):
        raise RuntimeError("backend 工单查询返回 data 不是列表")
    return data
