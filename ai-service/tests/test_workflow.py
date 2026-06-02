from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage, ToolMessage

from app.agent import workflow
from app.agent.workflow import run_agent
from app.config import config
from app.observability import get_llm_fallback_count
from app.schemas import AgentChatRequest, KnowledgeContextItem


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
            conversation_id="conv-1",
            message="支付失败怎么处理？",
            knowledge_context=[self.context],
        )

    def create_model(self, *responses, should_retrieve=True):
        model = Mock()
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=should_retrieve,
            reason="测试路由结果",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = responses
        model.with_structured_output.return_value = router_llm
        model.bind_tools.return_value = bound_model
        return model, bound_model

    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_uses_llm_answer_when_knowledge_exists(self, get_llm_model):
        model, _ = self.create_model(AIMessage(content="请先检查支付网关超时日志。"))
        get_llm_model.return_value = model

        response = run_agent(self.request)

        self.assertEqual("请先检查支付网关超时日志。", response.answer)
        self.assertTrue(response.citations[0].startswith("knowledge://document/1/chunk/2?"))
        model.with_structured_output.assert_not_called()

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
            knowledge_context=[],
        ))

        retrieve_knowledge.assert_called_once_with("支付失败怎么处理？", config.rag_top_k)
        self.assertEqual("请先检查支付网关超时日志。", response.answer)

    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_falls_back_when_llm_fails(self, get_llm_model):
        fallback_count_before = get_llm_fallback_count()
        model, _ = self.create_model(RuntimeError("模拟异常"))
        get_llm_model.return_value = model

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
            knowledge_context=[],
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
            knowledge_context=[],
        ))

        self.assertEqual("当前无法检索知识库。", response.answer)
        self.assertEqual([], response.citations)

    @patch("app.agent.nodes.execute_tool_calls")
    @patch("app.agent.nodes.retrieve_knowledge", return_value=[])
    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_executes_tool_and_calls_llm_again(
        self,
        get_llm_model,
        _,
        execute_tool_calls,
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
        execute_tool_calls.return_value = [
            ToolMessage(content='"2026-05-31T16:00:00+08:00"', tool_call_id="call-1"),
        ]

        response = run_agent(AgentChatRequest(
            conversation_id="conv-5",
            message="现在北京几点？",
            knowledge_context=[],
        ))

        self.assertEqual(0, _.call_count)
        execute_tool_calls.assert_called_once_with(tool_calls)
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
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=True,
            reason="追问涉及企业制度",
        )
        rewrite_llm = Mock()
        rewrite_llm.invoke.return_value = Mock(
            query="临时权限最长可以申请多少天？",
            reason="补充省略的临时权限主题",
        )
        bound_model = Mock()
        bound_model.invoke.side_effect = [
            AIMessage(content="请在权限平台提交申请。"),
            AIMessage(content="最长可以申请 30 天。"),
        ]
        model = Mock()
        model.with_structured_output.side_effect = [router_llm, rewrite_llm]
        model.bind_tools.return_value = bound_model
        get_llm_model.return_value = model
        retrieve_knowledge.return_value = []
        conversation_id = "conv-query-rewrite"

        run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="临时权限怎么申请？",
            knowledge_context=[KnowledgeContextItem(content="权限申请说明")],
        ))
        response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="最长可以申请几天？",
            knowledge_context=[],
        ))

        retrieve_knowledge.assert_called_once_with(
            "临时权限最长可以申请多少天？",
            config.rag_top_k,
        )
        self.assertEqual("最长可以申请 30 天。", response.answer)

    @patch("app.agent.nodes.get_llm_model")
    def test_run_agent_reuses_messages_without_leaking_previous_citations(self, get_llm_model):
        model, bound_model = self.create_model(
            AIMessage(content="第一轮回答"),
            AIMessage(content="第二轮回答"),
            should_retrieve=False,
        )
        get_llm_model.return_value = model
        conversation_id = "conv-memory"

        first_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="支付失败怎么处理？",
            knowledge_context=[self.context],
        ))
        second_response = run_agent(AgentChatRequest(
            conversation_id=conversation_id,
            message="再解释一下",
            knowledge_context=[],
        ))

        second_messages = bound_model.invoke.call_args_list[1].args[0]
        router_llm = model.with_structured_output.return_value
        router_prompt = router_llm.invoke.call_args.args[0][1]["content"]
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
            knowledge_context=[],
        ))
        run_agent(AgentChatRequest(
            conversation_id="conv-isolated-b",
            message="会话 B 问题",
            knowledge_context=[],
        ))

        second_messages = bound_model.invoke.call_args_list[1].args[0]
        self.assertFalse(any(message.content == "会话 A 回答" for message in second_messages))

    @patch.object(config, "checkpointer_provider", "redis")
    def test_run_agent_rejects_redis_provider_before_initialization(self):
        with patch.object(workflow, "_checkpointer_context", None):
            with self.assertRaisesRegex(RuntimeError, "Redis checkpointer 尚未初始化"):
                run_agent(self.request)
