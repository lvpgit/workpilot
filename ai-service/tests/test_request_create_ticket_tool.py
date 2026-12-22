import json
from unittest import TestCase
from unittest.mock import Mock, patch

from app.tools.request_create_ticket import create_ticket


class RequestCreateTicketToolTest(TestCase):
    """create_ticket 工具测试：验证后端内部接口调用、参数归一化和错误降级。"""

    @patch("app.config.config.agent_tool_internal_token", "mock-internal-token")
    def test_create_ticket_posts_to_backend_and_returns_created_ticket(self):
        response = Mock()
        response.read.return_value = json.dumps({
            "success": True,
            "data": {"id": 12},
        }).encode("utf-8")
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=None)

        with patch("app.tools.request_create_ticket.urlopen", return_value=response) as urlopen_mock:
            result = create_ticket.invoke({
                "title": " 支付失败 ",
                "description": " 支付网关超时 ",
                "priority": "HIGH",
            })

        request = urlopen_mock.call_args.args[0]
        body = json.loads(request.data.decode("utf-8"))
        self.assertEqual("http://localhost:8080/api/internal/agent-tools/tickets", request.full_url)
        self.assertEqual("mock-internal-token", request.get_header("X-internal-agent-token"))
        self.assertEqual("application/json", request.get_header("Content-type"))
        self.assertEqual({
            "title": "支付失败",
            "description": "支付网关超时",
            "priority": "HIGH",
        }, body)
        self.assertTrue(result["created"])
        self.assertEqual(12, result["ticket_id"])
        self.assertEqual("支付失败", result["ticket"]["title"])

    def test_create_ticket_returns_structured_error_when_backend_fails(self):
        with (
            patch("app.tools.request_create_ticket.urlopen", side_effect=OSError("connection refused")),
            patch("app.tools.request_create_ticket.logger.exception"),
        ):
            result = create_ticket.invoke({
                "title": "支付失败",
                "description": "支付网关超时",
                "priority": "HIGH",
            })

        self.assertFalse(result["created"])
        self.assertEqual("支付失败", result["ticket"]["title"])
        self.assertIn("error", result)

    def test_create_ticket_rejects_blank_title_before_backend_call(self):
        with (
            patch("app.tools.request_create_ticket.urlopen") as urlopen_mock,
            patch("app.tools.request_create_ticket.logger.exception"),
        ):
            result = create_ticket.invoke({
                "title": " ",
                "description": "支付网关超时",
                "priority": "HIGH",
            })

        urlopen_mock.assert_not_called()
        self.assertFalse(result["created"])
        self.assertIn("工单标题不能为空", result["error"])
