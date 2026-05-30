from unittest import TestCase
from unittest.mock import patch

from app.agent.workflow import run_agent
from app.observability import get_llm_fallback_count
from app.schemas import AgentChatRequest, KnowledgeContextItem


class WorkflowTest(TestCase):
    def setUp(self):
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

    @patch("app.agent.workflow.answer", return_value="请先检查支付网关超时日志。")
    def test_run_agent_uses_llm_answer_when_knowledge_exists(self, _):
        response = run_agent(self.request)

        self.assertEqual("请先检查支付网关超时日志。", response.answer)
        self.assertTrue(response.citations[0].startswith("knowledge://document/1/chunk/2?"))

    @patch("app.agent.workflow.answer", return_value="请先检查支付网关超时日志。")
    @patch("app.agent.workflow.retrieve_knowledge")
    def test_run_agent_retrieves_knowledge_when_context_is_not_provided(self, retrieve_knowledge, _):
        retrieve_knowledge.return_value = [self.context]

        response = run_agent(AgentChatRequest(
            conversation_id="conv-2",
            message="支付失败怎么处理？",
            knowledge_context=[],
        ))

        retrieve_knowledge.assert_called_once_with("支付失败怎么处理？")
        self.assertEqual("请先检查支付网关超时日志。", response.answer)

    @patch("app.agent.workflow.answer", side_effect=RuntimeError("模拟异常"))
    def test_run_agent_falls_back_when_llm_fails(self, _):
        fallback_count_before = get_llm_fallback_count()

        response = run_agent(self.request)

        self.assertTrue(response.answer.startswith("LLM 服务暂时不可用。"))
        self.assertIn("检查支付网关超时日志。", response.answer)
        self.assertEqual(fallback_count_before + 1, get_llm_fallback_count())

    @patch("app.agent.workflow.answer", return_value="当前知识库中没有足够信息。")
    @patch("app.agent.workflow.retrieve_knowledge", return_value=[])
    def test_run_agent_still_invokes_llm_when_no_knowledge_exists(self, _, answer):
        response = run_agent(AgentChatRequest(
            conversation_id="conv-2",
            message="你好",
            knowledge_context=[],
        ))

        answer.assert_called_once_with("你好", [])
        self.assertEqual("当前知识库中没有足够信息。", response.answer)
        self.assertEqual([], response.citations)

    @patch("app.agent.workflow.answer", side_effect=RuntimeError("模拟异常"))
    @patch("app.agent.workflow.retrieve_knowledge", return_value=[])
    def test_run_agent_falls_back_safely_when_llm_fails_without_knowledge(self, _, __):
        response = run_agent(AgentChatRequest(
            conversation_id="conv-3",
            message="现在北京几点？",
            knowledge_context=[],
        ))

        self.assertEqual("LLM 服务暂时不可用，且当前没有检索到可用的知识片段。", response.answer)
        self.assertEqual([], response.citations)
