from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage, HumanMessage, RemoveMessage, SystemMessage, ToolMessage
from langgraph.errors import GraphInterrupt

from app.agent.nodes import (
    build_response_node,
    call_llm_node,
    decide_retrieval_node,
    execute_approved_action_node,
    execute_tools_node,
    fallback_node,
    human_approval_node,
    prepare_prompt_node,
    record_conversation_node,
    reset_turn_node,
    retrieve_knowledge_node,
    retrieve_multimodal_assets_node,
    rewrite_retrieval_query_node,
    route_after_llm,
    route_after_retrieval_decision,
    route_after_tools,
    route_with_details,
    summarize_messages_node,
)
from app.agent.source_router import SourceRouteDecision
from app.agent.state import add_conversation_turns
from app.config import config
from app.observability import get_llm_fallback_count
from app.schemas import AgentChatAttachment, AgentChatRequest, KnowledgeContextItem


class NodesTest(TestCase):
    def test_reset_turn_node_clears_transient_state(self):
        result = reset_turn_node({
            "tool_rounds": 1,
            "visual_query": "上一轮的图片",
            "route_origin": "fallback",
            "retrieval_error": "RuntimeError",
            "error": "RuntimeError",
            "knowledge_context": [KnowledgeContextItem(content="旧知识片段")],
            "messages": [AIMessage(content="保留的历史消息")],
        })

        self.assertEqual(0, result["tool_rounds"])
        self.assertEqual("", result["visual_query"])
        self.assertEqual("", result["route_origin"])
        self.assertEqual([], result["knowledge_context"])
        self.assertEqual("", result["retrieval_query"])
        self.assertIsNone(result["retrieval_error"])
        self.assertIsNone(result["error"])
        self.assertNotIn("messages", result)
        self.assertNotIn("conversation_history", result)
        self.assertIsNone(result["pending_human_action"])
        self.assertIsNone(result["human_decision"])

    def test_add_conversation_turns_only_keeps_recent_history(self):
        history = [
            {"user_message": f"问题 {index}", "assistant_answer": f"回答 {index}"}
            for index in range(1, 6)
        ]

        result = add_conversation_turns(
            history,
            [{"user_message": "问题 6", "assistant_answer": "回答 6"}],
        )

        self.assertEqual(5, len(result))
        self.assertEqual("问题 2", result[0]["user_message"])
        self.assertEqual("问题 6", result[-1]["user_message"])

    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_uses_structured_output(self, get_llm_model):
        router_llm = Mock()
        router_llm.invoke.return_value = SourceRouteDecision(
            knowledge="none",
            reason="实时问题应使用工具",
        )
        get_llm_model.return_value.with_structured_output.return_value = router_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="现在北京几点？",
            ),
        }

        result = decide_retrieval_node(state)

        self.assertFalse(result["should_retrieve"])
        self.assertEqual("skip", result["retrieval_route"])
        self.assertEqual("实时问题应使用工具", result["retrieval_reason"])

    @patch("app.agent.nodes.get_llm_model")
    def test_router_model_precedes_topic_keywords(self, get_llm_model):
        """验证历史关键词不能抢先决定路由；get_llm_model 模拟结构化模型，无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        for question, knowledge in (
            ("将退款异常工单改为处理中", "none"),
            ("最近有哪些高优先级工单？", "none"),
            ("最近有什么AI相关的消息？", "none"),
            ("在公司网络外访问工作台需要先做什么？", "search"),
            ("退款已经超过二十四小时还是处理中，应该怎么办？", "search"),
            ("如何修改工单状态，按规定需要谁审批？", "search"),
        ):
            with self.subTest(question=question):
                router.invoke.return_value = SourceRouteDecision(knowledge=knowledge, reason="检索判断")
                request = AgentChatRequest(conversation_id="conv-0", message=question)
                result = route_with_details({"request": request})
                self.assertEqual("llm", result.origin)
                self.assertIn(question, router.invoke.call_args.args[0][1]["content"])
                self.assertEqual("direct" if knowledge == "none" else "rag", result.update["source_route"])
                self.assertEqual(knowledge == "search", result.update["should_retrieve"])

    @patch("app.agent.nodes.get_llm_model")
    def test_router_only_plans_retrieval(self, get_llm_model):
        """用模拟模型 get_llm_model 验证路由与工具目录、历史窗口无关，无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        router.invoke.return_value = SourceRouteDecision(knowledge="none", reason="无须查库")
        state = {
            "request": AgentChatRequest(conversation_id="conv-0", message="将工单 12 改为处理中"),
            "conversation_history": [{"user_message": "将工单 7 改为已解决", "assistant_answer": "当前无相应权限"}],
        }
        # 路由不得加载用户的工具清单，也不能生成用于裁掉历史的标记。
        with patch("app.agent.nodes.list_tools") as tools:
            result = decide_retrieval_node(state)
        tools.assert_not_called()
        prompt = router.invoke.call_args.args[0][1]["content"]
        self.assertIn("将工单 7 改为已解决", prompt)
        self.assertNotIn("当前无相应权限", prompt)
        self.assertEqual({"knowledge", "knowledge_query", "visual_query", "reason"}, set(SourceRouteDecision.model_fields))
        self.assertNotIn("tool_hint", result)
        self.assertNotIn("standalone_tool_request", result)

    @patch.object(config, "rag_query_rewrite_enabled", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_policy_subquery_without_visual_search(self, get_llm_model):
        """用模型桩 get_llm_model 验证业务与制度混合问题只检索制度部分，无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        router.invoke.return_value = SourceRouteDecision(
            knowledge="search", knowledge_query="待处理工单的处理时限", reason="需要公司时限规定",
        )
        request = AgentChatRequest(conversation_id="mixed", message="查 19 号工单，再说明待处理工单的规定时限")
        state = {"request": request}
        state.update(decide_retrieval_node(state))
        # 独立子查询不重复改写，主模型仍能看到原请求中的工单号。
        self.assertEqual("待处理工单的处理时限", rewrite_retrieval_query_node(state)["retrieval_query"])
        self.assertIn(request.message, prepare_prompt_node(state)["messages"][-1]["content"])
        get_llm_model.assert_called_once()

    @patch.object(config, "rag_query_rewrite_enabled", True)
    @patch.object(config, "MULTIMODAL_ASSET_SEARCH_ENABLED", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_mixed_plan_separates_text_and_visual_queries(self, get_llm_model):
        """验证双路检索用各自的查询且不重复改写；get_llm_model 模拟规划模型，无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        router.invoke.return_value = SourceRouteDecision(
            knowledge="search", knowledge_query="酒店住宿标准", visual_query="上次的酒店发票",
            reason="需要发票和差旅制度",
        )
        request = AgentChatRequest(conversation_id="mixed", message="按标准核对上次的发票", owner_username="alice")
        state = {"request": request}
        state.update(decide_retrieval_node(state))
        self.assertEqual("both", state["source_route"])
        state.update(rewrite_retrieval_query_node(state))
        router.invoke.assert_called_once()
        with (
            patch("app.agent.nodes.retrieve_knowledge", return_value=[]) as text_search,
            patch("app.agent.nodes.search_multimodal_assets", return_value=[]) as image_search,
        ):
            retrieve_knowledge_node(state)
            retrieve_multimodal_assets_node(state)
        self.assertEqual("酒店住宿标准", text_search.call_args.args[0])
        self.assertEqual("上次的酒店发票", image_search.call_args.args[0])
        self.assertEqual("alice", image_search.call_args.kwargs["owner_username"])

    @patch.object(config, "rag_context_reuse_enabled", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_reuse_and_visual_search_can_coexist(self, get_llm_model):
        """验证复用文本仍可找图，本轮附件只暴露类型；get_llm_model 模拟规划模型，无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        router.invoke.return_value = SourceRouteDecision(
            knowledge="reuse_recent", visual_query="昨天的票据", reason="已有规定，需要旧图",
        )
        recent = [KnowledgeContextItem(content="限额 500 元")]
        request = AgentChatRequest(
            conversation_id="mixed", message="按刚才的标准核对两张票据",
            attachments=[AgentChatAttachment(modality="image", objectKey="private-key", contentText="private-text")],
        )
        result = decide_retrieval_node({"request": request, "recent_knowledge_context": recent})
        self.assertFalse(result["should_retrieve"])
        self.assertTrue(result["should_retrieve_multimodal"])
        self.assertEqual(recent, result["knowledge_context"])
        prompt = router.invoke.call_args.args[0][-1]["content"]
        self.assertIn("本轮附件类型：image", prompt)
        self.assertNotIn("private-", prompt)

    @patch("app.agent.nodes.get_llm_model")
    def test_invalid_plan_never_falls_back_to_keywords(self, get_llm_model):
        """模拟模型输出不合法的计划，验证不会按旧关键词猜测或执行；无返回值。"""
        router = get_llm_model.return_value.with_structured_output.return_value
        router.invoke.return_value = {"knowledge": "unknown", "reason": "异常响应"}
        request = AgentChatRequest(conversation_id="invalid", message="把退款超时的工单改成处理中")
        with self.assertLogs("app.agent.nodes", level="ERROR"):
            result = decide_retrieval_node({"request": request})
        self.assertEqual("fallback", result["route_origin"])
        self.assertEqual("direct", result["source_route"])
        self.assertEqual("prepare_prompt", route_after_retrieval_decision(result))

    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_passes_history_to_router(self, get_llm_model):
        router_llm = Mock()
        router_llm.invoke.return_value = SourceRouteDecision(
            knowledge="search",
            reason="追问涉及企业制度",
        )
        get_llm_model.return_value.with_structured_output.return_value = router_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="最长可以申请几天？",
            ),
            "conversation_history": [{
                "user_message": "临时权限怎么申请？",
                "assistant_answer": "请在权限平台提交申请。",
            }],
        }

        result = decide_retrieval_node(state)

        router_prompt = router_llm.invoke.call_args.args[0][1]["content"]
        self.assertTrue(result["should_retrieve"])
        self.assertEqual("search", result["retrieval_route"])
        self.assertIn("临时权限怎么申请？", router_prompt)
        self.assertIn("最长可以申请几天？", router_prompt)

    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_reuses_recent_context_when_sufficient(self, get_llm_model):
        recent_context = [KnowledgeContextItem(content="临时权限最长可以申请 30 天。")]
        router_llm = Mock()
        router_llm.invoke.return_value = SourceRouteDecision(
            knowledge="reuse_recent",
            reason="最近片段已经包含答案",
        )
        get_llm_model.return_value.with_structured_output.return_value = router_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="最长可以申请几天？",
            ),
            "recent_knowledge_context": recent_context,
        }

        result = decide_retrieval_node(state)

        self.assertFalse(result["should_retrieve"])
        self.assertEqual("reuse_recent", result["retrieval_route"])
        self.assertEqual(recent_context, result["knowledge_context"])
        self.assertEqual("最近片段已经包含答案", result["retrieval_reason"])
        router_prompt = router_llm.invoke.call_args.args[0][1]["content"]
        self.assertIn("临时权限最长可以申请 30 天。", router_prompt)

    @patch.object(config, "rag_context_reuse_enabled", False)
    @patch("app.agent.nodes.get_llm_model")
    def test_decide_retrieval_node_does_not_reuse_recent_context_when_disabled(self, get_llm_model):
        recent_context = [KnowledgeContextItem(content="临时权限最长可以申请 30 天。")]
        router_llm = Mock()
        router_llm.invoke.return_value = SourceRouteDecision(
            knowledge="reuse_recent",
            reason="模型误判为可复用",
        )
        get_llm_model.return_value.with_structured_output.return_value = router_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-0",
                message="最长可以申请几天？",
            ),
            "recent_knowledge_context": recent_context,
        }

        result = decide_retrieval_node(state)

        self.assertTrue(result["should_retrieve"])
        self.assertEqual("search", result["retrieval_route"])
        self.assertNotIn("knowledge_context", result)
        router_prompt = router_llm.invoke.call_args.args[0][1]["content"]
        self.assertIn("最近知识片段：\n无", router_prompt)

    def test_route_after_retrieval_decision_skips_search(self):
        self.assertEqual(
            "prepare_prompt",
            route_after_retrieval_decision({"should_retrieve": False}),
        )

    def test_route_after_retrieval_decision_rewrites_before_search(self):
        self.assertEqual(
            "rewrite_retrieval_query",
            route_after_retrieval_decision({"should_retrieve": True}),
        )

    @patch("app.agent.nodes.get_llm_model")
    def test_rewrite_retrieval_query_node_accepts_single_turn(self, get_llm_model):
        """没有历史也能规范口语表达，只改检索词，不改发给回答模型的用户原话。"""
        rewrite_llm = get_llm_model.return_value.with_structured_output.return_value
        rewrite_llm.invoke.return_value = Mock(query="已扣款但订单仍显示待支付，如何排查？")
        request = AgentChatRequest(conversation_id="conv-1", message="钱扣了怎么还叫我付？")
        result = rewrite_retrieval_query_node({"request": request, "should_retrieve": True})
        self.assertEqual("已扣款但订单仍显示待支付，如何排查？", result["retrieval_query"])
        self.assertEqual("钱扣了怎么还叫我付？", request.message)
        rewrite_llm.invoke.assert_called_once()
        messages = rewrite_llm.invoke.call_args.args[0]
        self.assertEqual(messages[1], {"role": "user", "content": request.message})

    @patch("app.agent.nodes.get_llm_model")
    def test_rewrite_retrieval_query_node_preserves_visual_search_without_history(self, get_llm_model):
        """单独搜图时不为首次查询增加知识库改写请求。"""
        result = rewrite_retrieval_query_node({
            "request": AgentChatRequest(conversation_id="conv-1", message=" 找一张红色封面的图片 "),
            "should_retrieve": False,
            "should_retrieve_multimodal": True,
        })
        self.assertEqual("找一张红色封面的图片", result["retrieval_query"])
        get_llm_model.assert_not_called()

    @patch("app.agent.nodes.get_llm_model")
    def test_rewrite_retrieval_query_node_uses_history(self, get_llm_model):
        rewrite_llm = Mock()
        rewrite_llm.invoke.return_value = Mock(
            query="临时权限最长可以申请几天？",
            reason="补充省略的临时权限主题",
        )
        get_llm_model.return_value.with_structured_output.return_value = rewrite_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-1",
                message="最长可以申请几天？",
            ),
            "conversation_history": [{
                "user_message": "临时权限怎么申请？",
                "assistant_answer": "请在权限平台提交申请。",
            }],
        }

        result = rewrite_retrieval_query_node(state)

        self.assertEqual("临时权限最长可以申请几天？", result["retrieval_query"])
        rewrite_prompt = rewrite_llm.invoke.call_args.args[0][1]["content"]
        self.assertIn("临时权限怎么申请？", rewrite_prompt)

    @patch("app.agent.nodes.get_llm_model")
    def test_rewrite_retrieval_query_node_falls_back_to_original_message(self, get_llm_model):
        rewrite_llm = Mock()
        rewrite_llm.invoke.side_effect = RuntimeError("模拟异常")
        get_llm_model.return_value.with_structured_output.return_value = rewrite_llm
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-1",
                message="最长可以申请几天？",
            ),
            "conversation_history": [{
                "user_message": "临时权限怎么申请？",
                "assistant_answer": "请在权限平台提交申请。",
            }],
        }

        result = rewrite_retrieval_query_node(state)

        self.assertEqual("最长可以申请几天？", result["retrieval_query"])

    @patch("app.agent.nodes.config.rag_query_rewrite_enabled", False)
    @patch("app.agent.nodes.get_llm_model")
    def test_rewrite_retrieval_query_node_uses_original_message_when_disabled(self, get_llm_model):
        result = rewrite_retrieval_query_node({
            "request": AgentChatRequest(
                conversation_id="conv-1",
                message="最长可以申请几天？",
            ),
            "conversation_history": [{
                "user_message": "临时权限怎么申请？",
                "assistant_answer": "请在权限平台提交申请。",
            }],
        })

        self.assertEqual("最长可以申请几天？", result["retrieval_query"])
        get_llm_model.assert_not_called()

    @patch("app.agent.nodes.retrieve_knowledge")
    def test_retrieve_knowledge_node_searches_when_context_is_missing(self, retrieve_knowledge):
        context = KnowledgeContextItem(content="检索到的知识片段")
        retrieve_knowledge.return_value = [context]
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-2",
                message="测试问题",
            ),
        }

        result = retrieve_knowledge_node(state)

        self.assertEqual([context], result["knowledge_context"])
        retrieve_knowledge.assert_called_once()

    @patch("app.agent.nodes.retrieve_knowledge")
    def test_retrieve_knowledge_node_uses_rewritten_query(self, retrieve_knowledge):
        retrieve_knowledge.return_value = []
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-2",
                message="最长可以申请几天？",
            ),
            "retrieval_query": "临时权限最长可以申请几天？",
        }

        retrieve_knowledge_node(state)

        retrieve_knowledge.assert_called_once_with(
            "临时权限最长可以申请几天？",
            config.rag_top_k,
        )

    def test_prepare_prompt_node_builds_messages(self):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-3",
                message=" 现在几点？ ",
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

    @patch("app.agent.nodes.fetch_attachment_data_url", return_value="data:image/png;base64,aGk=")
    @patch("app.agent.nodes.get_llm_model")
    def test_call_llm_node_adds_image_attachment_as_multimodal_content(self, get_llm_model, fetch_attachment_data_url):
        model = Mock()
        bound_model = Mock()
        response = AIMessage(content="回答")
        model.bind_tools.return_value = bound_model
        bound_model.invoke.return_value = response
        get_llm_model.return_value = model
        request = AgentChatRequest(
            conversation_id="conv-image",
            message="看看这张图",
            attachments=[
                AgentChatAttachment(
                    fileName="screen.png",
                    contentType="image/png",
                    modality="image",
                    objectKey="agent-attachments/screen.png",
                )
            ],
        )

        result = call_llm_node({
            "request": request,
            "messages": [{"role": "user", "content": "看看这张图"}],
        })

        llm_messages = bound_model.invoke.call_args.args[0]
        content = llm_messages[0]["content"]
        self.assertEqual([response], result["messages"])
        self.assertIsInstance(content, list)
        self.assertIn("已附加 image_url", content[0]["text"])
        self.assertEqual("下面是图片 1：screen.png（image/png）。", content[1]["text"])
        self.assertEqual({"url": "data:image/png;base64,aGk="}, content[2]["image_url"])
        self.assertIn("attachment_count=1", result["tool_observations"])
        self.assertIn("attachment_image=screen.png; status=image_url_ready", result["tool_observations"])
        fetch_attachment_data_url.assert_called_once_with("agent-attachments/screen.png", "image/png")

    @patch("app.agent.nodes.fetch_attachment_data_url", side_effect=RuntimeError("download failed"))
    @patch("app.agent.nodes.get_llm_model")
    def test_call_llm_node_keeps_text_placeholder_when_image_download_fails(self, get_llm_model, fetch_attachment_data_url):
        model = Mock()
        bound_model = Mock()
        response = AIMessage(content="回答")
        model.bind_tools.return_value = bound_model
        bound_model.invoke.return_value = response
        get_llm_model.return_value = model
        request = AgentChatRequest(
            conversation_id="conv-image",
            message="看看这张图",
            attachments=[
                AgentChatAttachment(
                    fileName="screen.png",
                    contentType="image/png",
                    modality="image",
                    objectKey="agent-attachments/screen.png",
                )
            ],
        )

        result = call_llm_node({
            "request": request,
            "messages": [{"role": "user", "content": "看看这张图"}],
        })

        llm_messages = bound_model.invoke.call_args.args[0]
        content = llm_messages[0]["content"]
        self.assertEqual([response], result["messages"])
        self.assertIsInstance(content, str)
        self.assertIn("未获取到 image_url", content)
        self.assertIn("agent-attachments/screen.png", content)
        self.assertIn("attachment_count=1", result["tool_observations"])
        self.assertIn("attachment_image=screen.png; status=image_url_missing", result["tool_observations"])
        self.assertIn("attachment_image_unavailable=screen.png; reason=RuntimeError", result["tool_observations"])
        fetch_attachment_data_url.assert_called_once_with("agent-attachments/screen.png", "image/png")

    @patch.object(config, "AGENT_CONTEXT_MAX_CHARS", 1000)
    @patch.object(config, "AGENT_CONTEXT_RECENT_MESSAGES", 5)
    @patch.object(config, "AGENT_CONTEXT_MAX_MESSAGES", 4)
    @patch("app.agent.nodes.get_llm_model")
    def test_call_llm_node_invokes_model_with_context_window(self, get_llm_model):
        model = Mock()
        bound_model = Mock()
        response = AIMessage(content="回答")
        model.bind_tools.return_value = bound_model
        bound_model.invoke.return_value = response
        get_llm_model.return_value = model
        messages = [
            SystemMessage(content="系统提示"),
            HumanMessage(content="旧问题 1"),
            AIMessage(content="旧回答 1"),
            HumanMessage(content="旧问题 2"),
            AIMessage(content="旧回答 2"),
            HumanMessage(content="当前问题"),
        ]

        result = call_llm_node({"messages": messages})

        llm_messages = bound_model.invoke.call_args.args[0]
        self.assertEqual([response], result["messages"])
        self.assertEqual(6, len(messages))
        self.assertEqual(4, len(llm_messages))
        self.assertEqual("系统提示", llm_messages[0].content)
        self.assertEqual("旧问题 2", llm_messages[1].content)
        self.assertEqual("旧回答 2", llm_messages[2].content)
        self.assertEqual("当前问题", llm_messages[3].content)
        self.assertFalse(any(message.content == "旧问题 1" for message in llm_messages))

    @patch("app.agent.nodes.get_llm_model")
    def test_call_llm_node_injects_conversation_summary(self, get_llm_model):
        model = Mock()
        bound_model = Mock()
        response = AIMessage(content="回答")
        model.bind_tools.return_value = bound_model
        bound_model.invoke.return_value = response
        get_llm_model.return_value = model
        messages = [
            SystemMessage(content="系统提示"),
            HumanMessage(content="当前问题"),
        ]

        result = call_llm_node({
            "messages": messages,
            "conversation_summary": "用户叫小王，喜欢打台球。",
        })

        llm_messages = bound_model.invoke.call_args.args[0]
        self.assertEqual([response], result["messages"])
        self.assertEqual("系统提示", llm_messages[0].content)
        self.assertIn("较早对话摘要", llm_messages[1].content)
        self.assertIn("用户叫小王", llm_messages[1].content)
        self.assertEqual("当前问题", llm_messages[2].content)
        self.assertEqual(2, len(messages))

    @patch.object(config, "AGENT_SUMMARY_ENABLED", True)
    @patch.object(config, "AGENT_SUMMARY_TRIGGER_MESSAGES", 10)
    def test_summarize_messages_node_skips_when_below_threshold(self):
        messages = [
            SystemMessage(content="系统提示", id="s0"),
            HumanMessage(content="问题", id="h1"),
        ]

        result = summarize_messages_node({"messages": messages})

        self.assertEqual({}, result)

    @patch.object(config, "AGENT_SUMMARY_MAX_CHARS", 1000)
    @patch.object(config, "AGENT_SUMMARY_KEEP_MESSAGES", 2)
    @patch.object(config, "AGENT_SUMMARY_TRIGGER_MESSAGES", 5)
    @patch.object(config, "AGENT_SUMMARY_ENABLED", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_summarize_messages_node_summarizes_and_removes_old_messages(self, get_llm_model):
        summary_llm = Mock()
        summary_llm.invoke.return_value = AIMessage(content="更新后的摘要")
        get_llm_model.return_value = summary_llm
        messages = [
            SystemMessage(content="系统提示", id="s0"),
            HumanMessage(content="问题 1", id="h1"),
            AIMessage(content="回答 1", id="a1"),
            HumanMessage(content="问题 2", id="h2"),
            AIMessage(content="回答 2", id="a2"),
            HumanMessage(content="当前问题", id="h3"),
        ]

        result = summarize_messages_node({
            "messages": messages,
            "conversation_summary": "已有摘要",
            "summary_message_count": 3,
        })

        remove_messages = result["messages"]
        self.assertEqual("更新后的摘要", result["conversation_summary"])
        self.assertEqual(6, result["summary_message_count"])
        self.assertEqual(3, len(remove_messages))
        self.assertTrue(all(isinstance(message, RemoveMessage) for message in remove_messages))
        self.assertEqual(["h1", "a1", "h2"], [message.id for message in remove_messages])
        summary_prompt = summary_llm.invoke.call_args.args[0][1]["content"]
        self.assertIn("已有摘要", summary_prompt)
        self.assertIn("问题 1", summary_prompt)
        self.assertNotIn("当前问题", summary_prompt)

    @patch.object(config, "AGENT_SUMMARY_KEEP_MESSAGES", 2)
    @patch.object(config, "AGENT_SUMMARY_TRIGGER_MESSAGES", 5)
    @patch.object(config, "AGENT_SUMMARY_ENABLED", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_summarize_messages_node_skips_when_summary_llm_fails(self, get_llm_model):
        summary_llm = Mock()
        summary_llm.invoke.side_effect = RuntimeError("模拟摘要异常")
        get_llm_model.return_value = summary_llm
        messages = [
            SystemMessage(content="系统提示", id="s0"),
            HumanMessage(content="问题 1", id="h1"),
            AIMessage(content="回答 1", id="a1"),
            HumanMessage(content="问题 2", id="h2"),
            AIMessage(content="回答 2", id="a2"),
            HumanMessage(content="当前问题", id="h3"),
        ]

        result = summarize_messages_node({"messages": messages})

        self.assertEqual({}, result)

    @patch("app.agent.nodes.interrupt")
    def test_human_approval_node_interrupts_for_create_ticket_tool_call(self, interrupt_mock):
        interrupt_mock.return_value = {"type": "approve"}
        tool_calls = [{
            "name": "create_ticket",
            "args": {
                "title": " 支付失败 ",
                "description": " 支付网关超时 ",
                "priority": "high",
            },
            "id": "call-create-ticket",
            "type": "tool_call",
        }]
        state = {
            "messages": [AIMessage(content="", tool_calls=tool_calls)],
        }

        result = human_approval_node(state)

        interrupt_payload = interrupt_mock.call_args.args[0]
        self.assertEqual("human_interrupt", interrupt_payload["type"])
        self.assertEqual("create_ticket", interrupt_payload["actionType"])
        self.assertEqual("call-create-ticket", interrupt_payload["toolCallId"])
        self.assertEqual("支付失败", interrupt_payload["payload"]["title"])
        self.assertEqual("支付网关超时", interrupt_payload["payload"]["description"])
        self.assertEqual("HIGH", interrupt_payload["payload"]["priority"])
        self.assertEqual(["approve", "edit", "reject"], interrupt_payload["allowedDecisions"])
        self.assertEqual("approve", result["human_decision"]["type"])
        self.assertEqual("create_ticket", result["pending_human_action"]["action_type"])
        self.assertEqual("call-create-ticket", result["pending_human_action"]["tool_call_id"])
        self.assertIn("human_review_required=true", result["tool_observations"])
        self.assertIn("human_decision=approve", result["tool_observations"])

    @patch("app.agent.nodes.interrupt")
    def test_human_approval_node_normalizes_edit_decision(self, interrupt_mock):
        interrupt_mock.return_value = {
            "decision": "edit",
            "payload": {
                "title": "支付失败率升高",
                "description": "支付网关连续超时",
                "priority": "URGENT",
            },
            "reason": "补充更准确描述",
        }
        state = {
            "messages": [AIMessage(
                content="",
                tool_calls=[{
                    "name": "create_ticket",
                    "args": {
                        "title": "支付失败",
                        "description": "支付网关超时",
                        "priority": "HIGH",
                    },
                    "id": "call-create-ticket",
                    "type": "tool_call",
                }],
            )],
        }

        result = human_approval_node(state)

        self.assertEqual("edit", result["human_decision"]["type"])
        self.assertEqual("支付失败率升高", result["human_decision"]["payload"]["title"])
        self.assertEqual("补充更准确描述", result["human_decision"]["reason"])

    @patch("app.agent.nodes.interrupt")
    def test_human_approval_node_skips_readonly_tool_calls(self, interrupt_mock):
        state = {
            "messages": [AIMessage(
                content="",
                tool_calls=[{
                    "name": "search_tickets",
                    "args": {"priority": "HIGH"},
                    "id": "call-search",
                    "type": "tool_call",
                }],
            )],
        }

        result = human_approval_node(state)

        self.assertEqual({}, result)
        interrupt_mock.assert_not_called()

    @patch("app.agent.nodes.is_tool_allowed", return_value=True)
    @patch("app.agent.nodes.create_ticket")
    def test_execute_approved_action_node_creates_ticket_after_approval(self, create_ticket, _allowed):
        create_ticket.invoke.return_value = {
            "created": True,
            "ticket_id": 12,
            "ticket": {
                "id": 12,
                "title": "支付失败",
                "description": "支付网关超时",
                "priority": "HIGH",
            },
        }
        state = {
            "pending_human_action": {
                "action_type": "create_ticket",
                "tool_name": "create_ticket",
                "tool_call_id": "call-create-ticket",
                "payload": {
                    "title": "支付失败",
                    "description": "支付网关超时",
                    "priority": "HIGH",
                },
            },
            "human_decision": {"type": "approve"},
            "tool_rounds": 0,
            "tool_observations": ["human_review_required=true", "human_decision=approve"],
        }

        result = execute_approved_action_node(state)

        create_ticket.invoke.assert_called_once_with({
            "title": "支付失败",
            "description": "支付网关超时",
            "priority": "HIGH",
        })
        self.assertEqual(1, result["tool_rounds"])
        self.assertEqual("create_ticket", result["messages"][0].name)
        self.assertEqual("call-create-ticket", result["messages"][0].tool_call_id)
        self.assertIn('"ticket_id": 12', result["messages"][0].content)
        self.assertIn("human_review_required=true", result["tool_observations"])
        self.assertIn("created_ticket_id=12", result["tool_observations"])

    @patch("app.agent.nodes.is_tool_allowed", return_value=True)
    @patch("app.agent.nodes.create_ticket")
    def test_execute_approved_action_node_uses_edited_payload(self, create_ticket, _allowed):
        create_ticket.invoke.return_value = {
            "created": True,
            "ticket_id": 13,
            "ticket": {"id": 13},
        }
        state = {
            "pending_human_action": {
                "action_type": "create_ticket",
                "tool_name": "create_ticket",
                "tool_call_id": "call-create-ticket",
                "payload": {
                    "title": "支付失败",
                    "description": "支付网关超时",
                    "priority": "HIGH",
                },
            },
            "human_decision": {
                "type": "edit",
                "payload": {
                    "title": "支付失败率升高",
                    "priority": "urgent",
                },
            },
        }

        execute_approved_action_node(state)

        create_ticket.invoke.assert_called_once_with({
            "title": "支付失败率升高",
            "description": "支付网关超时",
            "priority": "URGENT",
        })

    @patch("app.agent.nodes.create_ticket")
    def test_execute_approved_action_node_returns_cancelled_tool_message_when_rejected(self, create_ticket):
        state = {
            "pending_human_action": {
                "action_type": "create_ticket",
                "tool_name": "create_ticket",
                "tool_call_id": "call-create-ticket",
                "payload": {
                    "title": "支付失败",
                    "description": "支付网关超时",
                    "priority": "HIGH",
                },
            },
            "human_decision": {
                "type": "reject",
                "reason": "暂不需要创建工单",
            },
        }

        result = execute_approved_action_node(state)

        create_ticket.invoke.assert_not_called()
        self.assertIn('"cancelled": true', result["messages"][0].content)
        self.assertIn("暂不需要创建工单", result["messages"][0].content)
        self.assertIn("human_action_cancelled=true", result["tool_observations"])

    @patch("app.agent.nodes.is_tool_allowed", return_value=True)
    @patch("app.agent.nodes.HUMAN_APPROVAL_TOOL_CONFIGS")
    def test_execute_approved_action_node_uses_registered_sensitive_tool_config(self, configs, _allowed):
        fake_tool = Mock()
        fake_tool.invoke.return_value = {
            "done": True,
            "operation_id": "op-1",
        }
        configs.__contains__.side_effect = lambda key: key == "fake_sensitive_tool"
        fake_config = {
            "tool_getter": lambda: fake_tool,
            "success_field": "done",
            "result_id_field": "operation_id",
            "result_id_observation": "operation_id",
            "payload_normalizer": lambda payload: {
                **payload,
                "normalized": True,
            },
        }
        configs.__getitem__.side_effect = lambda key: fake_config
        configs.get.side_effect = lambda key, default=None: fake_config if key == "fake_sensitive_tool" else default
        state = {
            "pending_human_action": {
                "action_type": "fake_sensitive_tool",
                "tool_name": "fake_sensitive_tool",
                "tool_call_id": "call-fake",
                "payload": {"value": "old"},
            },
            "human_decision": {
                "type": "edit",
                "payload": {"value": "new"},
            },
        }

        result = execute_approved_action_node(state)

        fake_tool.invoke.assert_called_once_with({
            "value": "new",
            "normalized": True,
        })
        self.assertEqual("fake_sensitive_tool", result["messages"][0].name)
        self.assertIn("tool_result_count=1", result["tool_observations"])
        self.assertIn("operation_id=op-1", result["tool_observations"])

    @patch("app.agent.nodes.execute_tool_calls_with_observations")
    def test_execute_tools_node_returns_incremental_tool_messages(self, execute_tool_calls_with_observations):
        tool_message = ToolMessage(content='"ok"', tool_call_id="call-1")
        execute_tool_calls_with_observations.return_value = {
            "messages": [tool_message],
            "tool_observations": ["tool_call=get_current_time", "tool_result_count=1"],
        }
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

        execute_tool_calls_with_observations.assert_called_once_with(tool_calls)
        self.assertEqual([tool_message], result["messages"])
        self.assertEqual(["tool_call=get_current_time", "tool_result_count=1"], result["tool_observations"])
        self.assertEqual(1, result["tool_rounds"])
        self.assertEqual(0, state["tool_rounds"])

    @patch("app.agent.nodes.execute_tool_calls_with_observations")
    def test_execute_tools_node_reraises_graph_interrupt(self, execute_tool_calls_with_observations):
        """工具内部调用 interrupt 时，execute_tools_node 必须让 GraphInterrupt 继续交给 LangGraph runtime。"""
        tool_calls = [{
            "name": "update_ticket_status",
            "args": {"ticket_id": 1, "status": "IN_PROGRESS"},
            "id": "call-1",
            "type": "tool_call",
        }]
        execute_tool_calls_with_observations.side_effect = GraphInterrupt(())

        with self.assertRaises(GraphInterrupt):
            execute_tools_node({
                "messages": [AIMessage(content="", tool_calls=tool_calls)],
                "tool_rounds": 0,
            })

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
                    heading_path="支付处理 > 失败排查",
                    content="检查支付网关日志。",
                    score=0.9,
                ),
            ],
            "retrieval_route": "search",
            "source_route": "rag",
            "retrieval_reason": "问题涉及企业排障流程",
            "retrieval_query": "支付失败怎么处理？",
            "tool_observations": ["tool_call=search_tickets", "tool_result_count=2"],
        }

        result = build_response_node(state)

        self.assertEqual("请检查支付网关日志。", result["answer"])
        self.assertTrue(result["ticket_suggested"])
        self.assertTrue(result["citations"][0].startswith("knowledge://document/1/chunk/2?"))
        self.assertIn("source_route=rag", result["steps"])
        self.assertIn("retrieval_route=search", result["steps"])
        self.assertIn("retrieval_reason=问题涉及企业排障流程", result["steps"])
        self.assertIn("retrieval_query=支付失败怎么处理？", result["steps"])
        self.assertIn("rag_top_k=5", result["steps"])
        self.assertIn("rag_final_count=1", result["steps"])
        self.assertIn(
            "rag_hit_1=score:0.9000; heading:支付处理 > 失败排查; preview:检查支付网关日志。",
            result["steps"],
        )
        self.assertIn("tool_call=search_tickets", result["steps"])
        self.assertIn("tool_result_count=2", result["steps"])

    def test_build_response_node_exposes_ticket_query_skip_reason(self):
        state = {
            "request": AgentChatRequest(
                conversation_id="conv-4",
                message="最近有哪些高优先级工单？",
            ),
            "messages": [AIMessage(content="当前有 2 个高优先级工单。")],
            "knowledge_context": [],
            "retrieval_route": "skip",
            "source_route": "direct",
            "retrieval_reason": "工单实时数据无需查询知识库",
            "tool_observations": ["tool_call=search_tickets"],
        }

        result = build_response_node(state)

        self.assertIn("source_route=direct", result["steps"])
        self.assertIn("retrieval_route=skip", result["steps"])
        self.assertIn("retrieval_reason=工单实时数据无需查询知识库", result["steps"])
        self.assertIn("tool_call=search_tickets", result["steps"])
        self.assertFalse(any(step.startswith("tool_hint=") for step in result["steps"]))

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

    def test_record_conversation_node_returns_incremental_history(self):
        result = record_conversation_node({
            "request": AgentChatRequest(
                conversation_id="conv-5",
                message=" 最长可以申请几天？ ",
            ),
            "answer": "最长可以申请 30 天。",
            "conversation_history": [{
                "user_message": "临时权限怎么申请？",
                "assistant_answer": "请在权限平台提交申请。",
            }],
        })

        self.assertEqual([{
            "user_message": "最长可以申请几天？",
            "assistant_answer": "最长可以申请 30 天。",
        }], result["conversation_history"])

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

    def test_route_after_llm_routes_sensitive_tool_call_to_human_approval(self):
        state = {
            "messages": [AIMessage(
                content="",
                tool_calls=[{
                    "name": "create_ticket",
                    "args": {},
                    "id": "call-create-ticket",
                    "type": "tool_call",
                }],
            )],
        }

        self.assertEqual("human_approval", route_after_llm(state))

    def test_route_after_llm_routes_text_response_to_builder(self):
        state = {"messages": [AIMessage(content="回答")]}

        self.assertEqual("build_response", route_after_llm(state))

    def test_route_after_tools_routes_error_to_fallback(self):
        self.assertEqual("fallback", route_after_tools({"error": "RuntimeError"}))
