"""用真实图和模拟 HTTP 验证工单工具授权，不调用真实模型或业务库。"""

import json
from unittest import TestCase
from unittest.mock import MagicMock, Mock, patch
from urllib.error import HTTPError

from langchain_core.messages import AIMessage, AIMessageChunk
from langgraph.types import Command

from app.agent import workflow
from app.agent.source_router import SourceRouteDecision
from app.agent.tool_context import GRANT_HEADER, ToolContext
from app.tools.update_ticket_status import _update_ticket_status_in_backend
from app.agent.tool_executor import execute_tool_call, list_tools, preflight_tool_calls
from app.agent.workflow import build_agent
from app.config import config
from app.schemas import AgentChatRequest, AgentResumeRequest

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
        self.router = self.model.with_structured_output.return_value.invoke
        self.router.return_value = SourceRouteDecision(
            standalone_tool_request=False, knowledge="none", tool_hint=READ, reason="查询业务数据"
        )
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

    def test_model_requests_status_confirmation_in_stream(self):
        """验证路由和主模型使用同一批授权工具，只有模型生成调用才发起审批。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        self.router.return_value = SourceRouteDecision(
            knowledge="none", tool_hint=CHANGE, standalone_tool_request=True, reason="工单与目标状态明确",
        )
        # 复现同一会话里曾出现过“先回复是”的错误示范。
        prior = "请回复“是”，我将为您发起变更请求。"
        self.graph.update_state(self.config, {
            "messages": [("system", "系统规则"), ("user", "将 7 号工单改为已解决"), ("assistant", prior)],
            "conversation_summary": "过去的操作曾要求先口头确认。",
            "conversation_history": [{"user_message": "将 7 号工单改为已解决", "assistant_answer": prior}],
        }, as_node="record_conversation")
        request = AgentChatRequest(conversation_id="access-test", message="帮我将编号为12的测试2026-12-25工单改为处理中")
        args = {"ticket_id": 12, "status": "IN_PROGRESS"}
        self.bound.stream.return_value = [AIMessageChunk(content="", tool_calls=[{
            "name": CHANGE, "args": args, "id": "model-call",
        }])]
        with (
            patch.object(workflow, "agent", self.graph),
            patch.object(config, "checkpointer_provider", "memory"),
            patch("app.agent.nodes.retrieve_knowledge") as retrieve,
        ):
            events = list(workflow.run_agent_stream(request, ToolContext("initial")))

        # 路由只读工具说明，不执行操作；主模型看到用户原话和完整的授权工具列表。
        router_messages = self.router.call_args.args[0]
        self.assertIn(CHANGE, router_messages[0]["content"])
        self.assertNotIn(CREATE, router_messages[0]["content"])
        self.assertIn(request.message, router_messages[1]["content"])
        self.assertIn("将 7 号工单改为已解决", router_messages[1]["content"])
        self.assertNotIn(prior, router_messages[1]["content"])
        sent = self.bound.stream.call_args.args[0]
        self.assertEqual(["system", "system", "human"], [message.type for message in sent])
        self.assertEqual("系统规则", sent[1].content)
        self.assertIn(request.message, sent[-1].content)
        self.assertIn(prior, [m.content for m in self.graph.get_state(self.config).values["messages"]])
        instruction = sent[0].content
        self.assertIn("本轮候选工具：update_ticket_status", instruction)
        self.assertIn("不要先用文字请用户确认", instruction)
        bound = self.model.bind_tools.call_args
        self.assertNotIn("tool_choice", bound.kwargs)
        self.assertTrue({READ, CHANGE} <= {tool.name for tool in bound.args[0]})
        retrieve.assert_not_called()
        steps = [event["message"] for event in events if event["type"] == "step"]
        self.assertIn("route_origin=llm", steps)
        self.assertIn("source_route=tool", steps)
        self.assertIn("retrieval_route=skip", steps)
        self.assertIn("tool_hint=update_ticket_status", steps)
        self.assertNotIn("tool_call=update_ticket_status", steps)
        self.assertTrue(self.http.call_args.args[0].full_url.endswith("/tickets/access?ticketId=12"))
        self.assertFalse(any(event["type"] == "answer_delta" for event in events))
        self.assertEqual("human_interrupt", events[-1]["type"])
        self.assertEqual(CHANGE, events[-1]["actionType"])
        self.assertEqual(args, events[-1]["payload"])
        self.update.assert_not_called()

    def test_followup_keeps_history_after_standalone_request(self):
        """在同一个会话连续提问，验证独立请求的窗口不会影响下轮指代。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        self.router.side_effect = [
            SourceRouteDecision(knowledge="none", tool_hint=READ, standalone_tool_request=True, reason="独立问题"),
            SourceRouteDecision(standalone_tool_request=False, knowledge="none", tool_hint=CHANGE, reason="需要上轮工单编号"),
        ]
        self.bound.invoke.return_value = AIMessage(content="工单编号是 12。")
        for question in ("查一下工单 12", "把刚才那张改为处理中"):
            request = AgentChatRequest(conversation_id="access-test", message=question)
            self.graph.invoke({"request": request}, self.config, context=ToolContext("initial"))

        # 第二轮仍能看到上一轮的问答，不能在切换窗口时删除历史消息。
        sent = self.bound.invoke.call_args.args[0]
        self.assertIn("查一下工单 12", sent[-3].content)
        self.assertEqual("工单编号是 12。", sent[-2].content)
        self.assertIn("把刚才那张改为处理中", sent[-1].content)
        self.update.assert_not_called()

    def test_no_change_receipt_survives_stream_and_history(self):
        """审批前已被网页改到目标状态时，核验流式回执、最终结果和历史消息一致。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        self.router.return_value = SourceRouteDecision(
            standalone_tool_request=False, knowledge="none", tool_hint=CHANGE, reason="请求变更"
        )
        self.bound.stream.return_value = [AIMessageChunk(content="", tool_calls=[{
            "id": "change", "name": CHANGE, "args": {"ticket_id": 12, "status": "RESOLVED"},
        }])]
        request = AgentChatRequest(conversation_id="access-test", message="将工单 12 改为已解决")
        resume = AgentResumeRequest(conversation_id="access-test", resume={"type": "approve"})
        self.update.side_effect = _update_ticket_status_in_backend
        with (
            patch.object(workflow, "agent", self.graph),
            patch.object(config, "checkpointer_provider", "memory"),
            patch("app.tools.update_ticket_status.urlopen") as send,
        ):
            # 后端正常处理了请求，但事务未改变工单，不可交给模型猜测执行结果。
            data = {"updated": False, "ticket": {"id": 12, "status": "RESOLVED"}}
            send.return_value.__enter__.return_value.read.return_value = json.dumps(
                {"success": True, "data": data}
            ).encode()
            pending = list(workflow.run_agent_stream(request, ToolContext("initial")))
            self.assertEqual("human_interrupt", pending[-1]["type"])
            send.assert_not_called()
            events = list(workflow.run_agent_resume_stream(resume, ToolContext("approved")))
            send.assert_called_once()

        self.bound.stream.assert_called_once()
        self.bound.invoke.assert_not_called()
        self.assertEqual("completed", events[-1]["type"])
        answer = "".join(event["delta"] for event in events if event["type"] == "answer_delta")
        self.assertIn("已经是“已解决”状态，本次未做修改", answer)
        self.assertEqual(answer, events[-1]["answer"])
        self.assertIn("tool_outcome=NO_CHANGE", events[-1]["steps"])
        self.assertEqual(answer, self.graph.get_state(self.config).values["messages"][-1].content)

    def test_update_requires_explicit_backend_result(self):
        """验证只有服务端明确确认写入才能提示成功，旧格式响应不能误报。无入参和返回值。"""
        ticket = {"id": 12, "status": "IN_PROGRESS"}
        for data, outcome in (
            ({"updated": True, "ticket": ticket}, "SUCCESS"),
            (ticket, "UNKNOWN"),
            ({"updated": "false", "ticket": ticket}, "UNKNOWN"),
            ({"updated": True, "ticket": {"id": 13, "status": "IN_PROGRESS"}}, "UNKNOWN"),
        ):
            with self.subTest(data=data), patch("app.tools.update_ticket_status.urlopen") as send:
                send.return_value.__enter__.return_value.read.return_value = json.dumps(
                    {"success": True, "data": data}
                ).encode()
                result = _update_ticket_status_in_backend({"ticket_id": 12, "status": "IN_PROGRESS"})
                self.assertEqual(outcome, result["outcome"])
                self.assertEqual(outcome == "SUCCESS", result["updated"])

    def test_tool_hint_does_not_force_a_write(self):
        """即使路由建议修改，也不能替没有返回工具调用的模型发起审批。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        self.router.return_value = SourceRouteDecision(
            standalone_tool_request=False, knowledge="none", tool_hint=CHANGE, reason="请求变更"
        )
        self.bound.invoke.return_value = AIMessage(content="请确认要处理的是哪张工单。")
        request = AgentChatRequest(conversation_id="access-test", message="请把工单 12 改为处理中")
        result = self.graph.invoke({"request": request}, self.config, context=ToolContext("initial"))
        self.assertEqual("skip", result["retrieval_route"])
        self.assertEqual(self.bound.invoke.return_value.content, result["answer"])
        self.assertFalse(result.get("__interrupt__"))
        self.http.assert_called_once()
        self.update.assert_not_called()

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

    def test_edit_target_requires_fresh_approval(self):
        """换工单时真实图再次中断，第二次批准前不能发起写入。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        result = self.run_call(CHANGE, {"ticket_id": 5, "status": "IN_PROGRESS"})
        self.assertTrue(result.get("__interrupt__"))
        self.update.assert_not_called()
        decision = {"type": "edit", "payload": {"ticket_id": 7}}
        resumed = self.graph.invoke(Command(resume=decision), self.config, context=ToolContext("edit"))
        self.assertEqual(7, resumed["__interrupt__"][0].value["payload"]["ticket_id"])
        self.update.assert_not_called()

        # 恢复时图会重放第一次决定，写入只能发生在新工单获得确认后。
        self.update.return_value = {"updated": True}
        self.bound.invoke.return_value = AIMessage(content="修改成功")
        final = self.graph.invoke(Command(resume={"type": "approve"}), self.config, context=ToolContext("approve"))
        self.assertFalse(final.get("__interrupt__"))
        self.update.assert_called_once_with({"ticket_id": 7, "status": "IN_PROGRESS"})
        self.assertEqual("approve", self.http.call_args.args[0].get_header(GRANT_HEADER.capitalize()))

    def test_edit_status_does_not_reapprove_or_forward_version(self):
        """原工单只改状态可直接执行，编辑内容中的版本不参与写入。无入参和返回值。"""
        self.http.return_value = self.access(READ, CHANGE)
        self.run_call(CHANGE, {"ticket_id": 5, "status": "IN_PROGRESS"})
        self.bound.invoke.return_value = AIMessage(content="已关闭")
        self.update.return_value = {"updated": True}
        decision = {"type": "edit", "payload": {"status": "CLOSED", "version": 99}}
        result = self.graph.invoke(Command(resume=decision), self.config, context=ToolContext("edit"))
        self.assertFalse(result.get("__interrupt__"))
        self.update.assert_called_once_with({"ticket_id": 5, "status": "CLOSED"})

    def test_conflict_is_not_retried(self):
        """后端返回 409 时告诉模型未修改，不自动重试。无入参和返回值。"""
        # 调用真实 HTTP 封装，只替换传输层。
        with patch("app.tools.update_ticket_status.urlopen") as send:
            send.side_effect = HTTPError("http://localhost/", 409, "Conflict", {}, None)
            result = _update_ticket_status_in_backend({"ticket_id": 5, "status": "CLOSED"})
        self.assertEqual(409, result["status_code"])
        self.assertEqual("version_conflict", result["error_type"])
        self.assertFalse(result["updated"])
        self.assertIn("未修改", result["error"])
        self.assertEqual("CONFLICT", result["outcome"])
        self.assertIn("本次未修改", result["receipt"])
        send.assert_called_once()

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
            self.assertNotIn(READ, {item.name for item in list_tools()})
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
