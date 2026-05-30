from unittest import TestCase

from app.agent.tool_executor import execute_tool_call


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
