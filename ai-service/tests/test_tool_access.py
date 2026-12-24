"""用真实图和模拟 HTTP 验证工单工具授权，不调用真实模型或业务库。"""

import json
from unittest import TestCase
from unittest.mock import MagicMock, Mock, patch

from langchain_core.messages import AIMessage, AIMessageChunk
from langgraph.types import Command

from app.agent import workflow
from app.agent.nodes import _format_available_tools_for_router
from app.agent.tool_context import GRANT_HEADER, ToolContext
from app.agent.tool_executor import execute_tool_call, list_tools, preflight_tool_calls
from app.agent.workflow import build_agent
from app.config import config
from app.schemas import AgentChatRequest

READ = "search_tickets"
CREATE = "create_ticket"
CHANGE = "update_ticket_status"


class ToolAccessTest(TestCase):
    """验证绑定、工具执行、人工确认和恢复阶段的权限边界。"""

    def setUp(self):
        """为每个用例创建独立图和模拟模型，所有权限请求只读本地桩。"""
        self.graph = build_agent()
        self.config = {"configurable": {"thread_id": "access-test"}}
        self.http = self.enterContext(patch("app.agent.tool_context.urlopen"))
        self.model = self.enterContext(patch("app.agent.nodes.get_llm_model")).return_value
        self.bound = self.model.bind_tools.return_value
        self.update = self.enterContext(patch("app.tools.update_ticket_status._update_ticket_status_in_backend"))
        self.create = self.enterContext(patch("app.agent.nodes.create_ticket"))

    @staticmethod
    def access(*tools):
        """根据工具名构造后端可用工具列表的模拟响应。"""
        response = MagicMock()
        response.__enter__.return_value.read.return_value = json.dumps({"success": True, "data": tools}).encode()
        return response

    def run_call(self, name, args):
        """模拟模型提出指定工具调用，返回执行完成或等待确认的真实图状态。"""
        self.bound.invoke.return_value = AIMessage(content="", tool_calls=[{"name": name, "args": args, "id": "call"}])
        request = AgentChatRequest(conversation_id="access-test", message="查询工单")
        return self.graph.invoke({"request": request}, self.config, context=ToolContext("initial"))

    def test_read_only_scope_filters_binding_and_blocks_forged_call(self):
        """只读用户即使遇到模型生成写请求，也不应该收到审批或出现未配对的工具消息。"""
        self.http.return_value = self.access(READ)
        result = self.run_call(CREATE, {"title": "申请", "description": "原因", "priority": "HIGH"})
        bound = {tool.name for tool in self.model.bind_tools.call_args.args[0]}
        self.assertTrue({READ, "get_current_time"} <= bound)
        self.assertTrue({CREATE, CHANGE}.isdisjoint(bound))
        self.assertFalse(result.get("__interrupt__"))
        self.assertFalse(result["messages"][-1].tool_calls)
        self.assertIn("未执行", result["answer"])
        self.create.invoke.assert_not_called()
        self.http.assert_called_once()

    def test_target_check_blocks_cross_department_before_interrupt(self):
        """用户有一般修改权，但目标不在修改范围内时，必须在工具中断前拒绝。"""
        self.http.side_effect = [self.access(READ, CHANGE), self.access(READ)]
        result = self.run_call(CHANGE, {"ticket_id": 9, "status": "IN_PROGRESS"})
        self.assertFalse(result.get("__interrupt__"))
        self.assertIn("无权修改", result["answer"])
        request = self.http.call_args.args[0]
        self.assertTrue(request.full_url.endswith("/tickets/access?ticketId=9"))
        self.assertEqual("initial", request.get_header(GRANT_HEADER.capitalize()))
        self.update.assert_not_called()

    def test_stream_denial_produces_an_answer_without_approval(self):
        """流式请求被拒绝时，前端收到拒绝原因和完成事件，不进入待确认状态。"""
        self.http.side_effect = [self.access(READ, CHANGE), self.access(READ)]
        self.bound.stream.return_value = [AIMessageChunk(content="", tool_calls=[{
            "id": "call", "name": CHANGE, "args": {"ticket_id": 9, "status": "IN_PROGRESS"},
        }])]
        request = AgentChatRequest(conversation_id="access-test", message="查询工单")
        with patch.object(workflow, "agent", self.graph), patch.object(config, "checkpointer_provider", "memory"):
            events = list(workflow.run_agent_stream(request, ToolContext("stream")))
        self.assertNotIn("human_interrupt", [event["type"] for event in events])
        self.assertEqual("completed", events[-1]["type"])
        answer = "".join(event["delta"] for event in events if event["type"] == "answer_delta")
        self.assertIn("无权修改", answer)
        self.assertEqual(answer, events[-1]["answer"])
        self.update.assert_not_called()

    def test_resume_uses_new_grant_and_does_not_reapprove_old_target(self):
        """已授权目标只预检一次，恢复后将编辑过的参数交给后端最终校验。"""
        self.http.side_effect = [self.access(READ, CHANGE) for _ in range(3)]
        result = self.run_call(CHANGE, {"ticket_id": 5, "status": "IN_PROGRESS"})
        self.assertTrue(result.get("__interrupt__"))
        self.update.assert_not_called()
        self.update.return_value = {"updated": False, "status_code": 403}
        self.bound.invoke.return_value = AIMessage(content="修改被拒绝")
        decision = {"type": "edit", "payload": {"ticket_id": 7}}
        resumed = self.graph.invoke(Command(resume=decision), self.config, context=ToolContext("resume"))
        self.assertFalse(resumed.get("__interrupt__"))
        self.update.assert_called_once_with({"ticket_id": 7, "status": "IN_PROGRESS"})
        self.assertEqual("resume", self.http.call_args.args[0].get_header(GRANT_HEADER.capitalize()))
        self.assertEqual(3, self.http.call_count)

    def test_revocation_during_confirmation_blocks_create(self):
        """撤权后恢复审批，不执行已不可用的创建工具。"""
        self.http.side_effect = [self.access(CREATE), self.access(CREATE), self.access(READ)]
        result = self.run_call(CREATE, {"title": "申请", "description": "原因", "priority": "HIGH"})
        self.assertTrue(result.get("__interrupt__"))
        self.bound.invoke.return_value = AIMessage(content="权限不足")
        self.graph.invoke(Command(resume={"type": "approve"}), self.config, context=ToolContext("resume"))
        self.create.invoke.assert_not_called()

    def test_executor_rechecks_access_and_keeps_non_ticket_tools(self):
        """预检服务故障时，路由、绑定和执行均关闭工单能力，其他工具仍可用。"""
        self.http.side_effect = TimeoutError()
        context = ToolContext("offline")
        tool = Mock()
        with (
            patch("app.agent.tool_executor.current_tool_context", return_value=context),
            patch.dict("app.agent.tool_executor._TOOLS_BY_NAME", {READ: tool}),
        ):
            self.assertNotIn(READ, _format_available_tools_for_router())
            self.assertIn("get_current_time", {item.name for item in list_tools()})
            result = execute_tool_call({"id": "1", "name": READ, "args": {}})
        self.assertIn("permission_denied", result.content)
        tool.invoke.assert_not_called()
        self.http.assert_called_once()

    def test_preflight_rejects_expired_rights_invalid_ids_and_mixed_writes(self):
        """模型绑定后撤权、无法核验、编号错误和混合写调用都不能发起确认。"""
        self.http.side_effect = [self.access(READ, CHANGE, CREATE), self.access(READ), TimeoutError()]
        with patch("app.agent.tool_executor.current_tool_context", return_value=ToolContext("one-run")):
            self.assertIn("无权", preflight_tool_calls([{"name": CHANGE, "args": {"ticket_id": 5}}]))
            self.assertIn("暂时无法核实", preflight_tool_calls([{"name": CREATE}]))
            self.assertIn("有效的工单编号", preflight_tool_calls([{"name": CHANGE, "args": {"ticket_id": True}}]))
            self.assertIn("一次只能", preflight_tool_calls([{"name": READ}, {"name": CREATE}]))
        self.assertEqual(3, self.http.call_count)
