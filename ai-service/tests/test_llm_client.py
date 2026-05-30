from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage

from app.agent.llm_client import answer
from app.schemas import KnowledgeContextItem


class LlmClientTest(TestCase):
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
