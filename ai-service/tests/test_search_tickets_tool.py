import json
from unittest import TestCase
from unittest.mock import Mock, patch

from app.agent.tool_executor import list_tools
from app.tools import AGENT_TOOLS
from app.tools.search_tickets import search_tickets


class SearchTicketsToolTest(TestCase):
    @patch("app.config.config.agent_tool_internal_token", "mock-internal-token")
    def test_search_tickets_calls_backend_and_returns_ticket_list(self):
        response = Mock()
        response.read.return_value = json.dumps({
            "success": True,
            "data": [
                {
                    "id": 1,
                    "title": "支付失败",
                    "description": "支付网关超时",
                    "priority": "HIGH",
                    "status": "OPEN",
                }
            ],
        }).encode("utf-8")
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=None)

        with patch("app.tools.search_tickets.urlopen", return_value=response) as urlopen_mock:
            result = search_tickets.invoke({
                "keyword": " 支付 ",
                "status": "OPEN",
                "priority": "HIGH",
                "limit": 100,
            })

        request = urlopen_mock.call_args.args[0]
        self.assertIn("/internal/agent-tools/tickets/search?", request.full_url)
        self.assertIn("keyword=%E6%94%AF%E4%BB%98", request.full_url)
        self.assertIn("status=OPEN", request.full_url)
        self.assertIn("priority=HIGH", request.full_url)
        self.assertIn("limit=50", request.full_url)
        self.assertEqual("mock-internal-token", request.get_header("X-internal-agent-token"))
        self.assertEqual(1, result["count"])
        self.assertEqual("支付失败", result["tickets"][0]["title"])

    def test_search_tickets_returns_structured_error_when_backend_fails(self):
        with (
            patch("app.tools.search_tickets.urlopen", side_effect=OSError("connection refused")),
            patch("app.tools.search_tickets.logger.exception"),
        ):
            result = search_tickets.invoke({"keyword": "支付"})

        self.assertEqual([], result["tickets"])
        self.assertEqual(0, result["count"])
        self.assertIn("error", result)

    def test_search_tickets_is_registered_for_agent(self):
        tool_names = {tool.name for tool in AGENT_TOOLS}
        self.assertIn("search_tickets", tool_names)
        self.assertNotIn("search_tickets", {tool.name for tool in list_tools()})
