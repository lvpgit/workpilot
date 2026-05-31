from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage, ToolMessage

from app.agent.nodes import (
    build_response_node,
    call_llm_node,
    decide_retrieval_node,
    execute_tools_node,
    fallback_node,
    prepare_prompt_node,
    reset_turn_node,
    retrieve_knowledge_node,
    route_after_llm,
    route_after_retrieval_decision,
    route_after_tools,
)
from app.observability import get_llm_fallback_count
from app.schemas import AgentChatRequest, KnowledgeContextItem


class NodesTest(TestCase):
    def test_reset_turn_node_clears_transient_state(self):
        result = reset_turn_node({
            "tool_rounds": 1,
            "retrieval_error": "RuntimeError",
            "error": "RuntimeError",
            "knowledge_context": [KnowledgeContextItem(content="旧知识片段")],
            "messages": [AIMessage(content="保留的历史消息")],
        })

        self.assertEqual(0, result["tool_rounds"])
        self.assertEqual([], result["knowledge_context"])
        self.assertIsNone(result["retrieval_error"])
        self.assertIsNone(result["error"])
        self.assertNotIn("messages", result)

    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_uses_structured_output(self, get_llm_model):
        router_llm = Mock()
        router_llm.invoke.return_value = Mock(
            should_retrieve=False,
            reason="实时问题应使用工具",
        )
        get_llm_model.return_value.with_structured_output.return_value = router_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="现在北京几点？",
                knowledge_context=[],
            ),
        }

        result = decide_retrieval_node(state)

        self.assertFalse(result["should_retrieve"])
        self.assertEqual("实时问题应使用工具", result["retrieval_reason"])

    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_reuses_request_context_without_llm(self, get_llm_model):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="支付失败怎么处理？",
                knowledge_context=[KnowledgeContextItem(content="已有知识片段")],
            ),
        }

        result = decide_retrieval_node(state)

        self.assertFalse(result["should_retrieve"])
        self.assertEqual(state["request"].knowledge_context, result["knowledge_context"])
        get_llm_model.assert_not_called()

    def test_route_after_retrieval_decision_skips_search(self):
        self.assertEqual(
            "prepare_prompt",
            route_after_retrieval_decision({"should_retrieve": False}),
        )

    def test_retrieve_knowledge_node_reuses_request_context(self):
        context = KnowledgeContextItem(content="已有知识片段")
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-1",
                message="测试问题",
                knowledge_context=[context],
            ),
        }

        result = retrieve_knowledge_node(state)

        self.assertEqual([context], result["knowledge_context"])

    @patch("app.agent.nodes.retrieve_knowledge")
    def test_retrieve_knowledge_node_searches_when_context_is_missing(self, retrieve_knowledge):
        context = KnowledgeContextItem(content="检索到的知识片段")
        retrieve_knowledge.return_value = [context]
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-2",
                message="测试问题",
                knowledge_context=[],
            ),
        }

        result = retrieve_knowledge_node(state)

        self.assertEqual([context], result["knowledge_context"])
        retrieve_knowledge.assert_called_once()

    def test_prepare_prompt_node_builds_messages(self):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-3",
                message=" 现在几点？ ",
                knowledge_context=[],
            ),
            "knowledge_context": [],
        }

        result = prepare_prompt_node(state)

        self.assertEqual("system", result["messages"][0]["role"])
        self.assertIn("现在几点？", result["messages"][1]["content"])

    def test_prepare_prompt_node_only_appends_user_message_after_first_turn(self):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-3",
                message=" 继续说 ",
                knowledge_context=[],
            ),
            "knowledge_context": [],
            "messages": [AIMessage(content="上一轮回答")],
        }

        result = prepare_prompt_node(state)

        self.assertEqual(1, len(result["messages"]))
        self.assertEqual("user", result["messages"][0]["role"])
        self.assertIn("继续说", result["messages"][0]["content"])

    @patch("app.agent.nodes.get_llm_model")
    def test_call_llm_node_binds_tools_and_returns_incremental_response(self, get_llm_model):
        model = Mock()
        bound_model = Mock()
        response = AIMessage(content="回答")
        model.bind_tools.return_value = bound_model
        bound_model.invoke.return_value = response
        get_llm_model.return_value = model
        messages = [{"role": "user", "content": "测试问题"}]

        result = call_llm_node({"messages": messages})

        model.bind_tools.assert_called_once()
        bound_model.invoke.assert_called_once_with(messages)
        self.assertEqual([response], result["messages"])

    @patch("app.agent.nodes.execute_tool_calls")
    def test_execute_tools_node_returns_incremental_tool_messages(self, execute_tool_calls):
        tool_message = ToolMessage(content='"ok"', tool_call_id="call-1")
        execute_tool_calls.return_value = [tool_message]
        tool_calls = [{
            "name": "get_current_time",
            "args": {"timezone": "Asia/Shanghai"},
            "id": "call-1",
            "type": "tool_call",
        }]
        state = {
            "messages": [AIMessage(content="", tool_calls=tool_calls)],
            "tool_rounds": 0,
        }

        result = execute_tools_node(state)

        execute_tool_calls.assert_called_once_with(tool_calls)
        self.assertEqual([tool_message], result["messages"])
        self.assertEqual(1, result["tool_rounds"])
        self.assertEqual(0, state["tool_rounds"])

    def test_build_response_node_builds_answer_and_citations(self):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-4",
                message="支付失败怎么处理？",
            ),
            "messages": [AIMessage(content="请检查支付网关日志。")],
            "knowledge_context": [
                KnowledgeContextItem(
                    document_id=1,
                    chunk_id=2,
                    content="检查支付网关日志。",
                    score=0.9,
                ),
            ],
        }

        result = build_response_node(state)

        self.assertEqual("请检查支付网关日志。", result["answer"])
        self.assertTrue(result["ticket_suggested"])
        self.assertTrue(result["citations"][0].startswith("knowledge://document/1/chunk/2?"))

    def test_fallback_node_records_fallback(self):
        fallback_count_before = get_llm_fallback_count()
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-5",
                message="你好",
            ),
            "knowledge_context": [],
        }

        result = fallback_node(state)

        self.assertEqual("LLM 服务暂时不可用，且当前没有检索到可用的知识片段。", result["answer"])
        self.assertEqual(fallback_count_before + 1, get_llm_fallback_count())

    def test_route_after_llm_routes_tool_call_to_executor(self):
        state = {
            "messages": [AIMessage(
                content="",
                tool_calls=[{
                    "name": "get_current_time",
                    "args": {},
                    "id": "call-1",
                    "type": "tool_call",
                }],
            )],
        }

        self.assertEqual("execute_tools", route_after_llm(state))

    def test_route_after_llm_routes_text_response_to_builder(self):
        state = {"messages": [AIMessage(content="回答")]}

        self.assertEqual("build_response", route_after_llm(state))

    def test_route_after_tools_routes_error_to_fallback(self):
        self.assertEqual("fallback", route_after_tools({"error": "RuntimeError"}))
