from unittest import TestCase
from unittest.mock import Mock, patch

from app.agent.attachment_content_client import (
    build_data_url,
    fetch_attachment_bytes,
    fetch_attachment_data_url,
)


class AttachmentContentClientTest(TestCase):
    """附件内容客户端测试：验证 ai-service 通过 backend 内部接口下载附件字节。"""

    @patch("app.config.config.agent_tool_internal_token", "mock-internal-token")
    def test_fetch_attachment_bytes_calls_backend_internal_endpoint(self):
        response = Mock()
        response.read.return_value = b"image-bytes"
        response.__enter__ = Mock(return_value=response)
        response.__exit__ = Mock(return_value=None)

        with patch("app.agent.attachment_content_client.urlopen", return_value=response) as urlopen_mock:
            content = fetch_attachment_bytes("agent-attachments/2026-07-01/screen.png", "image/png")

        request = urlopen_mock.call_args.args[0]
        self.assertEqual(b"image-bytes", content)
        self.assertIn("/internal/agent-tools/attachments/content?", request.full_url)
        self.assertIn("objectKey=agent-attachments%2F2026-07-01%2Fscreen.png", request.full_url)
        self.assertIn("contentType=image%2Fpng", request.full_url)
        self.assertEqual("mock-internal-token", request.get_header("X-internal-agent-token"))

    def test_build_data_url_encodes_content(self):
        self.assertEqual("data:image/png;base64,aGk=", build_data_url(b"hi", "image/png"))

    def test_fetch_attachment_data_url_downloads_and_encodes_content(self):
        with patch("app.agent.attachment_content_client.fetch_attachment_bytes", return_value=b"hi"):
            data_url = fetch_attachment_data_url("agent-attachments/1.png", "image/png")

        self.assertEqual("data:image/png;base64,aGk=", data_url)
