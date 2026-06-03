from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage

from app.agent.llm_client import SYSTEM_PROMPT, answer, build_user_prompt
from app.schemas import KnowledgeContextItem


class LlmClientTest(TestCase):
    def test_build_user_prompt_allows_general_conversation_without_knowledge(self):
        prompt = build_user_prompt("我叫小王，我喜欢打台球", [])

        self.assertIn("未检索到相关知识片段", prompt)
        self.assertIn("我叫小王，我喜欢打台球", prompt)
        self.assertNotIn("自我介绍", prompt)
        self.assertNotIn("表达偏好", prompt)
        self.assertNotIn("请直接自然回应", prompt)
        self.assertNotIn("请简短确认你已理解", prompt)
        self.assertNotIn("请基于以上知识片段回答用户问题", prompt)

    def test_system_prompt_owns_general_conversation_rules(self):
        self.assertIn("自我介绍", SYSTEM_PROMPT)
        self.assertIn("表达偏好", SYSTEM_PROMPT)
        self.assertIn("可以直接自然回应", SYSTEM_PROMPT)
        self.assertIn("不要因为没有知识片段就拒答", SYSTEM_PROMPT)

    def test_build_user_prompt_keeps_knowledge_first_when_context_exists(self):
        prompt = build_user_prompt(
            "临时权限最长可以申请几天？",
            [KnowledgeContextItem(content="临时权限最长可以申请 30 天。")],
        )

        self.assertIn("临时权限最长可以申请 30 天。", prompt)
        self.assertIn("临时权限最长可以申请几天？", prompt)
        self.assertNotIn("请优先基于以上知识片段回答用户问题", prompt)

    @patch("app.agent.llm_client.get_llm_model")
    def test_answer_executes_tool_call_and_returns_second_llm_response(self, get_llm_model):
        model = Mock()
        model.bind_tools.return_value = model
        model.invoke.side_effect = [
            AIMessage(
                content="",
                tool_calls=[{
                    "id": "call-1",
                    "name": "get_current_time",
                    "args": {"timezone": "Asia/Shanghai"},
                }],
            ),
            AIMessage(content="当前上海时间已获取。"),
        ]
        get_llm_model.return_value = model

        result = answer("现在北京几点？", [])

        self.assertEqual("当前上海时间已获取。", result)
        self.assertEqual(2, model.invoke.call_count)
        second_messages = model.invoke.call_args_list[1].args[0]
        self.assertEqual("get_current_time", second_messages[-1].name)
