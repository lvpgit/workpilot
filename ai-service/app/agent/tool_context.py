"""工单权限仅在当前图执行中使用，不交给模型，也不写入会话历史。"""

import json
import logging
from dataclasses import dataclass, field
from functools import cached_property
from http.client import HTTPException
from urllib.request import Request, urlopen

from langgraph.runtime import get_runtime

from app.config import config

logger = logging.getLogger(__name__)
GRANT_HEADER = "X-Agent-Tool-Grant"


@dataclass(frozen=True)
class ToolContext:
    """每次 invoke、stream 或恢复执行独立创建，避免不同用户和轮次复用授权。"""

    grant: str | None = field(default=None, repr=False)

    @cached_property
    def ticket_tools(self) -> frozenset[str] | None:
        """返回本次执行的工单工具集合，供路由和模型绑定复用；None 表示未能确认权限。"""
        return self.fetch_ticket_tools()

    def fetch_ticket_tools(self, ticket_id: int | None = None) -> frozenset[str] | None:
        """向后端查询最新工具权限；传入工单编号时同时检查目标范围，失败返回 None。"""
        if not self.grant:
            return None

        url = config.backend_base_url.rstrip("/") + "/internal/agent-tools/tickets/access"
        if ticket_id is not None:
            url += f"?ticketId={ticket_id}"

        # 只传本次运行的服务端凭据，不接受模型指定用户或角色。
        try:
            request = Request(url, headers={
                "X-Internal-Agent-Token": config.agent_tool_internal_token,
                GRANT_HEADER: self.grant,
            })
            with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
                payload = json.load(response)
            if isinstance(payload, dict) and payload.get("success") is True:
                tools = payload.get("data")
                if isinstance(tools, list) and all(isinstance(name, str) for name in tools):
                    return frozenset(tools)
            logger.warning("后端返回的工单工具权限格式无效")
        except (OSError, HTTPException, ValueError, TypeError) as error:
            logger.warning("暂时无法校验工单权限，异常类型=%s", type(error).__name__)
        return None


def current_tool_context() -> ToolContext | None:
    """获取本次图执行的委托上下文，单独调试或没有有效上下文时返回 None。"""
    try:
        runtime = get_runtime()
    except RuntimeError:
        return None
    context = runtime.context if runtime is not None else None
    return context if isinstance(context, ToolContext) else None


def ticket_headers(service_token: str) -> dict[str, str]:
    """根据内部服务令牌和本次图运行上下文构建请求头，缺少委托时由后端拒绝。"""
    headers = {"X-Internal-Agent-Token": service_token}
    context = current_tool_context()
    if context and context.grant:
        headers[GRANT_HEADER] = context.grant
    return headers
