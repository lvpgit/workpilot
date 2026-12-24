from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage, ToolMessage
from langgraph.types import Command

from app.agent import workflow
from app.agent.nodes import QueryRewriteResult, SourceRouteDecision
from app.agent.workflow import (
    delete_agent_checkpoint,
    run_agent,
    run_agent_resume_stream,
    run_agent_stream,
)
from app.config import config
from app.observability import get_llm_fallback_count
from app.schemas import AgentChatRequest, AgentResumeRequest, KnowledgeContextItem


class FakeMessageChunk:
    """用于模拟 LangGraph messages stream 中的 LLM 消息增量。"""

    def __init__(self, content):
        self.content = content


class FakeStreamingAgent:
    """用于模拟会产生步骤、非回答 token、回答 token 和最终状态的 LangGraph Agent。"""

    def __init__(self):
        self.stream_input = None
        self.stream_config = None
        self.stream_mode = None

    def stream(self, stream_input, config=None, stream_mode=None, context=None):
        self.stream_input = stream_input
        self.stream_config = config
        self.stream_mode = stream_mode

        yield ("updates", {"decide_retrieval": {"retrieval_route": "general"}})
        yield ("custom", {"type": "router_debug", "delta": "不应推给前端"})
        yield ("custom", {"type": "answer_delta", "delta": "你好"})
        yield ("custom", {"type": "answer_delta", "delta": "，我是 WorkPilot。"})
        yield ("updates", {"execute_tools": {
            "tool_observations": ["tool_call=search_tickets", "tool_result_count=2"],
        }})
        yield ("updates", {"build_response": {
            "answer": "你好，我是 WorkPilot。",
            "steps": ["识别用户意图", "tool_call=search_tickets", "tool_result_count=2", "生成回答"],
            "citations": [],
            "ticket_suggested": False,
        }})


class FailingStreamingAgent:
    """用于模拟 LangGraph 流式执行过程中抛出异常的 Agent。"""

    def stream(self, *_args, **_kwargs):
        raise RuntimeError("stream failed")
        yield


class FakeInterrupt:
    """用于模拟 LangGraph 在 updates stream 中返回的 Interrupt 对象。"""

    def __init__(self, value, interrupt_id="interrupt-1"):
        self.value = value
        self.id = interrupt_id


class InterruptingStreamingAgent:
    """用于模拟流式执行过程中触发人工确认中断的 Agent。"""

    def __init__(self):
        self.stream_input = None
        self.stream_config = None
        self.stream_mode = None

    def stream(self, stream_input, config=None, stream_mode=None, context=None):
        self.stream_input = stream_input
        self.stream_config = config
        self.stream_mode = stream_mode

        yield ("updates", {
            "__interrupt__": (
                FakeInterrupt({
                    "action_type": "create_ticket",
                    "tool_call_id": "call-create-ticket",
                    "message": "是否创建工单？",
                    "payload": {"title": "支付失败", "priority": "HIGH"},
                    "allowed_decisions": ["approve", "reject", "edit"],
                }),
            ),
        })
        yield ("updates", {"build_response": {"answer": "不应继续执行"}})


class ResumeStreamingAgent:
    """用于模拟人工确认后继续执行并正常完成的 Agent。"""

    def __init__(self):
        self.stream_input = None
        self.stream_config = None
        self.stream_mode = None

    def stream(self, stream_input, config=None, stream_mode=None, context=None):
        self.stream_input = stream_input
        self.stream_config = config
        self.stream_mode = stream_mode

        yield ("updates", {"execute_approved_action": {
            "tool_observations": ["tool_call=create_ticket", "human_decision=approve"],
        }})
        yield ("custom", {"type": "answer_delta", "delta": "工单已创建。"})
        yield ("updates", {"build_response": {
            "answer": "工单已创建。",
            "steps": ["执行已确认操作", "生成回答"],
            "citations": [],
            "ticket_suggested": False,
        }})


def _routing_model(router_llm, bound_model, follow_up_query: str | None = None) -> Mock:
    """组合路由和回答模拟器，返回按输出类型独立处理查询改写的模型。"""
    def rewrite(messages):
        """单轮保留原话，带历史的改写请求返回用例指定的独立检索词。"""
        prompt = messages[-1]["content"]
        query = follow_up_query if follow_up_query and "最近对话历史：" in prompt else prompt
        return QueryRewriteResult(query=query, reason="模拟检索词改写")

    # 首轮也可能改写，不能让改写调用消耗下一轮的路由判断。
    rewriter = Mock()
    rewriter.invoke.side_effect = rewrite
    model = Mock()
    model.with_structured_output.side_effect = {
        SourceRouteDecision: router_llm,
        QueryRewriteResult: rewriter,
    }.__getitem__
    model.bind_tools.return_value = bound_model
    return model


class WorkflowTest(TestCase):
    def setUp(self):
        self.checkpointer_provider_patcher = patch.object(
            config,
            "checkpointer_provider",
            "memory",
        )
        self.checkpointer_provider_patcher.start()
        self.addCleanup(self.checkpointer_provider_patcher.stop)

        self.context = KnowledgeContextItem(
            document_id=1,
            document_title="支付排障手册",
            file_name="payment.md",
            chunk_id=2,
            chunk_index=0,
            content="检查支付网关超时日志。",
            score=0.91,
        )
        self.request = AgentChatRequest(
            conversation_id=f"conv-{id(self)}",
            message="支付失败怎么处理？",
        )

    def create_model(self, *responses, should_retrieve=True):
        """创建带结构化路由和工具绑定能力的 LLM mock。"""
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=should_retrieve,
            should_reuse_recent_context=False,
            reason="测试路由结果",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = responses
        return _routing_model(router_llm, bound_model), bound_model

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_uses_llm_answer_when_knowledge_exists(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        model, _ = self.create_model(AIMessage(content="请先检查支付网关超时日志。"))
        get_llm_model.return_value = model
        retrieve_knowledge.return_value = [self.context]

        response = run_agent(self.request)

        self.assertEqual("请先检查支付网关超时日志。", response.answer)
        self.assertTrue(response.citations[0].startswith("knowledge://document/1/chunk/2?"))
        retrieve_knowledge.assert_called_once_with("支付失败怎么处理？", config.rag_top_k)

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_retrieves_knowledge_when_context_is_not_provided(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        model, _ = self.create_model(AIMessage(content="请先检查支付网关超时日志。"))
        get_llm_model.return_value = model
        retrieve_knowledge.return_value = [self.context]

        response = run_agent(AgentChatRequest(
            conversation_id="conv-2",
            message="支付失败怎么处理？",
        ))

        retrieve_knowledge.assert_called_once_with("支付失败怎么处理？", config.rag_top_k)
        self.assertEqual("请先检查支付网关超时日志。", response.answer)

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_falls_back_when_llm_fails(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        fallback_count_before = get_llm_fallback_count()
        model, _ = self.create_model(RuntimeError("模拟异常"))
        get_llm_model.return_value = model
        retrieve_knowledge.return_value = [self.context]

        response = run_agent(self.request)

        self.assertTrue(response.answer.startswith("LLM 服务暂时不可用。"))
        self.assertIn("检查支付网关超时日志。", response.answer)
        self.assertEqual(fallback_count_before + 1, get_llm_fallback_count())

    @patch("app.agent.nodes.retrieve_knowledge", return_value=[])
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_still_invokes_llm_when_no_knowledge_exists(
        self,
        get_llm_model,
        _,
    ):
        model, bound_model = self.create_model(AIMessage(content="当前知识库中没有足够信息。"))
        get_llm_model.return_value = model

        response = run_agent(AgentChatRequest(
            conversation_id="conv-3",
            message="你好",
        ))

        bound_model.invoke.assert_called_once()
        self.assertEqual("当前知识库中没有足够信息。", response.answer)
        self.assertEqual([], response.citations)

    @patch("app.agent.nodes.retrieve_knowledge", side_effect=RuntimeError("模拟检索异常"))
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_continues_when_retrieval_fails(
        self,
        get_llm_model,
        _,
    ):
        model, _ = self.create_model(AIMessage(content="当前无法检索知识库。"))
        get_llm_model.return_value = model

        response = run_agent(AgentChatRequest(
            conversation_id="conv-4",
            message="你好",
        ))

        self.assertEqual("当前无法检索知识库。", response.answer)
        self.assertEqual([], response.citations)

    @patch("app.agent.nodes.execute_tool_calls_with_observations")
    @patch("app.agent.nodes.retrieve_knowledge", return_value=[])
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_executes_tool_and_calls_llm_again(
        self,
        get_llm_model,
        _,
        execute_tool_calls_with_observations,
    ):
        tool_calls = [{
            "name": "get_current_time",
            "args": {"timezone": "Asia/Shanghai"},
            "id": "call-1",
            "type": "tool_call",
        }]
        model, bound_model = self.create_model(
            AIMessage(content="", tool_calls=tool_calls),
            AIMessage(content="当前北京时间为 16:00。"),
            should_retrieve=False,
        )
        get_llm_model.return_value = model
        execute_tool_calls_with_observations.return_value = {
            "messages": [
                ToolMessage(content='"2026-05-31T16:00:00+08:00"', tool_call_id="call-1"),
            ],
            "tool_observations": ["tool_call=get_current_time", "tool_result_count=1"],
        }

        response = run_agent(AgentChatRequest(
            conversation_id="conv-5",
            message="现在北京几点？",
        ))

        self.assertEqual(0, _.call_count)
        execute_tool_calls_with_observations.assert_called_once_with(tool_calls)
        self.assertEqual(2, bound_model.invoke.call_count)
        self.assertEqual("当前北京时间为 16:00。", response.answer)
        self.assertEqual(1, model.with_structured_output.call_count)

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_rewrites_follow_up_before_retrieval(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        """验证首轮按原话检索，第二轮用补全后的问题再次检索。"""
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=True,
            should_reuse_recent_context=False,
            reason="追问涉及企业制度且最近片段不足",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = [
            AIMessage(content="请在权限平台提交申请。"),
            AIMessage(content="最长可以申请 30 天。"),
        ]
        get_llm_model.return_value = _routing_model(router_llm, bound_model, "临时权限最长可以申请多少天？")
        retrieve_knowledge.side_effect = [
            [KnowledgeContextItem(content="权限申请说明")],
            [],
        ]
        conversation_id = "conv-query-rewrite"

        run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="临时权限怎么申请？",
        ))
        response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="最长可以申请几天？",
        ))

        self.assertEqual("临时权限怎么申请？", retrieve_knowledge.call_args_list[0].args[0])
        self.assertEqual(
            "临时权限最长可以申请多少天？",
            retrieve_knowledge.call_args_list[1].args[0],
        )
        self.assertEqual(config.rag_top_k, retrieve_knowledge.call_args_list[1].args[1])
        self.assertEqual("最长可以申请 30 天。", response.answer)

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_reuses_recent_knowledge_for_follow_up(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        """验证复用足够的历史片段时不再查库，回答仍保留引用。"""
        context = KnowledgeContextItem(
            document_id=7,
            document_title="权限申请说明",
            file_name="permission.md",
            chunk_id=8,
            chunk_index=0,
            content="临时权限最长可以申请 30 天。",
            score=0.92,
        )
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=False,
            should_reuse_recent_context=True,
            reason="最近片段已经包含最长申请天数",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = [
            AIMessage(content="临时权限最长可以申请 30 天。"),
            AIMessage(content="最长可以申请 30 天。"),
        ]
        get_llm_model.return_value = _routing_model(router_llm, bound_model)
        retrieve_knowledge.return_value = [context]
        conversation_id = "conv-reuse-recent-knowledge"

        first_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="临时权限最长可以申请几天？",
        ))
        second_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="那最长是多久？",
        ))

        retrieve_knowledge.assert_called_once_with("临时权限最长可以申请几天？", config.rag_top_k)
        self.assertTrue(first_response.citations)
        self.assertTrue(second_response.citations)
        self.assertTrue(second_response.citations[0].startswith("knowledge://document/7/chunk/8?"))
        self.assertEqual("最长可以申请 30 天。", second_response.answer)

    @patch("app.agent.nodes.retrieve_knowledge")
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_reuses_messages_without_leaking_previous_citations(
        self,
        get_llm_model,
        retrieve_knowledge,
    ):
        """验证普通追问可看到前一轮对话，但不会继承上轮的知识引用。"""
        router_llm = Mock()
        router_llm.invoke.side_effect = [
            Mock(
                should_retrieve=True,
                should_reuse_recent_context=False,
                reason="首轮涉及企业知识",
            ),
            Mock(
                should_retrieve=False,
                should_reuse_recent_context=False,
                reason="普通追问不检索",
            ),
        ]
        bound_model = Mock()
        bound_model.invoke.side_effect = [
            AIMessage(content="第一轮回答"),
            AIMessage(content="第二轮回答"),
        ]
        get_llm_model.return_value = _routing_model(router_llm, bound_model)
        retrieve_knowledge.return_value = [self.context]
        conversation_id = "conv-memory"

        first_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="支付失败怎么处理？",
        ))
        second_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="再解释一下",
        ))

        second_messages = bound_model.invoke.call_args_list[1].args[0]
        router_prompt = router_llm.invoke.call_args_list[1].args[0][1]["content"]
        self.assertEqual(1, sum(message.type == "system" for message in second_messages))
        self.assertTrue(any(message.content == "第一轮回答" for message in second_messages))
        self.assertIn("支付失败怎么处理？", router_prompt)
        self.assertIn("再解释一下", router_prompt)
        self.assertTrue(first_response.citations)
        self.assertEqual([], second_response.citations)

    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_keeps_different_conversations_isolated(self, get_llm_model):
        model, bound_model = self.create_model(
            AIMessage(content="会话 A 回答"),
            AIMessage(content="会话 B 回答"),
            should_retrieve=False,
        )
        get_llm_model.return_value = model

        run_agent(AgentChatRequest(
            conversation_id="conv-isolated-a",
            message="会话 A 问题",
        ))
        run_agent(AgentChatRequest(
            conversation_id="conv-isolated-b",
            message="会话 B 问题",
        ))

        second_messages = bound_model.invoke.call_args_list[1].args[0]
        self.assertFalse(any(message.content == "会话 A 回答" for message in second_messages))

    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_allows_general_conversation_without_knowledge(self, get_llm_model):
        model, bound_model = self.create_model(
            AIMessage(content="你好，我是 WorkPilot。很高兴认识你，小王。"),
            should_retrieve=False,
        )
        get_llm_model.return_value = model

        response = run_agent(AgentChatRequest(
            conversation_id="conv-general-conversation",
            message="我叫小王，我喜欢打台球",
        ))

        llm_messages = bound_model.invoke.call_args.args[0]
        system_prompt = llm_messages[0].content
        user_prompt = llm_messages[-1].content
        self.assertEqual("你好，我是 WorkPilot。很高兴认识你，小王。", response.answer)
        self.assertIn("可以直接自然回应", system_prompt)
        self.assertIn("不要因为没有知识片段就拒答", system_prompt)
        self.assertIn("我叫小王，我喜欢打台球", user_prompt)
        self.assertIn("未检索到相关知识片段", user_prompt)
        self.assertNotIn("请直接自然回应", user_prompt)
        self.assertNotIn("请简短确认你已理解", user_prompt)
        self.assertEqual([], response.citations)

    @patch.object(config, "AGENT_CONTEXT_MAX_CHARS", 10000)
    @patch.object(config, "AGENT_CONTEXT_RECENT_MESSAGES", 4)
    @patch.object(config, "AGENT_CONTEXT_MAX_MESSAGES", 4)
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_limits_llm_messages_for_long_conversation(self, get_llm_model):
        model, bound_model = self.create_model(
            *[
                AIMessage(content=f"长对话回答 {index}")
                for index in range(1, 7)
            ],
            should_retrieve=False,
        )
        get_llm_model.return_value = model
        conversation_id = "conv-long-context-window"

        for index in range(1, 7):
            run_agent(AgentChatRequest(
                conversation_id=conversation_id,
                message=f"长对话问题 {index}",
            ))

        last_llm_messages = bound_model.invoke.call_args_list[-1].args[0]
        last_llm_contents = [
            getattr(message, "content", "")
            for message in last_llm_messages
        ]
        self.assertLessEqual(len(last_llm_messages), 4)
        self.assertEqual(1, sum(message.type == "system" for message in last_llm_messages))
        self.assertTrue(any("长对话问题 6" in content for content in last_llm_contents))
        self.assertFalse(any("长对话问题 1" in content for content in last_llm_contents))
        self.assertFalse(any(content == "长对话回答 1" for content in last_llm_contents))

    @patch.object(config, "AGENT_SUMMARY_MAX_CHARS", 1000)
    @patch.object(config, "AGENT_SUMMARY_KEEP_MESSAGES", 2)
    @patch.object(config, "AGENT_SUMMARY_TRIGGER_MESSAGES", 5)
    @patch.object(config, "AGENT_SUMMARY_ENABLED", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_summarizes_old_messages_before_llm_call(self, get_llm_model):
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=False,
            should_reuse_recent_context=False,
            reason="普通对话不检索",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = [
            AIMessage(content="回答 1"),
            AIMessage(content="回答 2"),
            AIMessage(content="回答 3"),
        ]
        model = Mock()
        model.with_structured_output.return_value = router_llm
        model.bind_tools.return_value = bound_model
        model.invoke.return_value = AIMessage(content="用户前面连续询问了长对话问题。")
        get_llm_model.return_value = model
        conversation_id = "conv-summary-window"

        for index in range(1, 4):
            run_agent(AgentChatRequest(
                conversation_id=conversation_id,
                message=f"长对话问题 {index}",
            ))

        third_llm_messages = bound_model.invoke.call_args_list[-1].args[0]
        third_llm_contents = [
            getattr(message, "content", "")
            for message in third_llm_messages
        ]
        model.invoke.assert_called_once()
        self.assertTrue(any("较早对话摘要" in content for content in third_llm_contents))
        self.assertTrue(any("用户前面连续询问了长对话问题" in content for content in third_llm_contents))
        self.assertFalse(any("长对话问题 1" in content for content in third_llm_contents))
        self.assertTrue(any("长对话问题 3" in content for content in third_llm_contents))

    @patch.object(config, "checkpointer_provider", "redis")
    def test_run_agent_rejects_redis_provider_before_initialization(self):
        with patch.object(workflow, "_checkpointer_context", None):
            with self.assertRaisesRegex(RuntimeError, "Redis checkpointer 尚未初始化"):
                run_agent(self.request)

    def test_run_agent_stream_emits_steps_deltas_and_completed_event(self):
        fake_agent = FakeStreamingAgent()

        with patch.object(workflow, "agent", fake_agent):
            events = list(run_agent_stream(self.request))

        self.assertEqual({
            "request": self.request,
            "stream_answer_enabled": True,
        }, fake_agent.stream_input)
        self.assertEqual(
            {"configurable": {"thread_id": self.request.conversation_id}},
            fake_agent.stream_config,
        )
        self.assertEqual(["updates", "custom"], fake_agent.stream_mode)
        self.assertEqual("step", events[0]["type"])
        self.assertEqual("decide_retrieval", events[0]["node"])
        self.assertIn(
            "tool_call=search_tickets",
            [event["message"] for event in events if event["type"] == "step"],
        )
        self.assertIn(
            "tool_result_count=2",
            [event["message"] for event in events if event["type"] == "step"],
        )
        self.assertEqual(
            ["你好", "，我是 WorkPilot。"],
            [event["delta"] for event in events if event["type"] == "answer_delta"],
        )
        self.assertEqual("completed", events[-1]["type"])
        self.assertEqual("你好，我是 WorkPilot。", events[-1]["answer"])
        self.assertEqual(
            ["识别用户意图", "tool_call=search_tickets", "tool_result_count=2", "生成回答"],
            events[-1]["steps"],
        )

    def test_run_agent_stream_emits_failed_event_when_graph_stream_fails(self):
        with patch.object(workflow, "agent", FailingStreamingAgent()):
            events = list(run_agent_stream(self.request))

        self.assertEqual(1, len(events))
        self.assertEqual("failed", events[0]["type"])
        self.assertEqual("RuntimeError", events[0]["error"])
        self.assertEqual("stream failed", events[0]["message"])

    def test_run_agent_stream_emits_human_interrupt_and_stops(self):
        fake_agent = InterruptingStreamingAgent()

        with patch.object(workflow, "agent", fake_agent):
            events = list(run_agent_stream(self.request))

        self.assertEqual(1, len(events))
        self.assertEqual("human_interrupt", events[0]["type"])
        self.assertEqual(self.request.conversation_id, events[0]["conversation_id"])
        self.assertEqual("interrupt-1", events[0]["interrupt_id"])
        self.assertEqual("create_ticket", events[0]["actionType"])
        self.assertEqual("call-create-ticket", events[0]["toolCallId"])
        self.assertEqual("是否创建工单？", events[0]["message"])
        self.assertEqual({"title": "支付失败", "priority": "HIGH"}, events[0]["payload"])
        self.assertEqual(["approve", "reject", "edit"], events[0]["allowedDecisions"])
        self.assertFalse(any(event["type"] == "completed" for event in events))

    def test_run_agent_resume_stream_uses_command_resume_and_completed_event(self):
        fake_agent = ResumeStreamingAgent()
        request = AgentResumeRequest(
            conversation_id="conv-resume",
            resume={"type": "approve"},
        )

        with patch.object(workflow, "agent", fake_agent):
            events = list(run_agent_resume_stream(request))

        self.assertIsInstance(fake_agent.stream_input, Command)
        self.assertIn("approve", repr(fake_agent.stream_input))
        self.assertEqual(
            {"configurable": {"thread_id": "conv-resume"}},
            fake_agent.stream_config,
        )
        self.assertEqual(["updates", "custom"], fake_agent.stream_mode)
        self.assertIn(
            "human_decision=approve",
            [event["message"] for event in events if event["type"] == "step"],
        )
        self.assertEqual("completed", events[-1]["type"])
        self.assertEqual("工单已创建。", events[-1]["answer"])

    def test_delete_agent_checkpoint_deletes_thread(self):
        checkpointer = Mock()
        compiled_agent = Mock()
        compiled_agent.checkpointer = checkpointer

        with patch.object(workflow, "agent", compiled_agent):
            delete_agent_checkpoint(" conv-delete ")

        checkpointer.delete_thread.assert_called_once_with("conv-delete")

    @patch.object(config, "checkpointer_provider", "redis")
    def test_delete_agent_checkpoint_rejects_redis_provider_before_initialization(self):
        with patch.object(workflow, "_checkpointer_context", None):
            with self.assertRaisesRegex(RuntimeError, "Redis checkpointer 尚未初始化"):
                delete_agent_checkpoint("conv-delete")
