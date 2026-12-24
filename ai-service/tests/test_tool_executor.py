from unittest import TestCase
from unittest.mock import Mock, patch

from app.agent.tool_executor import execute_tool_call, execute_tool_calls_with_observations


class ToolExecutorTest(TestCase):
    def test_execute_tool_call_returns_tool_message(self):
        result = execute_tool_call({
            "id": "call-1",
            "name": "get_current_time",
            "args": {"timezone": "Asia/Shanghai"},
        })

        self.assertEqual("call-1", result.tool_call_id)
        self.assertEqual("get_current_time", result.name)
        self.assertIn("Asia/Shanghai", result.content)

    def test_execute_tool_call_rejects_unregistered_tool(self):
        with self.assertRaisesRegex(ValueError, "不允许调用工具"):
            execute_tool_call({
                "id": "call-2",
                "name": "delete_everything",
                "args": {},
            })

    def test_execute_tool_calls_with_observations_returns_messages_and_metadata(self):
        tool = Mock()
        tool.name = "search_tickets"
        tool.invoke.return_value = {
            "tickets": [{"id": 1}, {"id": 2}],
            "count": 2,
            "filters": {"priority": "HIGH"},
        }
        with (
            patch("app.agent.tool_executor._TOOLS_BY_NAME", {"search_tickets": tool}),
            patch("app.agent.tool_executor.current_tool_context", return_value=Mock(ticket_tools={"search_tickets"})),
        ):
            result = execute_tool_calls_with_observations([{
                "id": "call-3",
                "name": "search_tickets",
                "args": {"priority": "HIGH"},
            }])

        self.assertEqual(1, len(result["messages"]))
        self.assertEqual("search_tickets", result["messages"][0].name)
        self.assertEqual(["tool_call=search_tickets", "tool_result_count=2"], result["tool_observations"])
