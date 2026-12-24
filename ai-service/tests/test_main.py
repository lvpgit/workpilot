import asyncio
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.config import config
from app.main import app, format_sse_event, lifespan


class MainTest(IsolatedAsyncioTestCase):
    @patch("app.main.shutdown_agent")
    @patch("app.main.initialize_agent")
    async def test_lifespan_initializes_and_shuts_down_agent(
        self,
        initialize_agent,
        shutdown_agent,
    ):
        async with lifespan(app):
            initialize_agent.assert_called_once_with()
            shutdown_agent.assert_not_called()
            await asyncio.sleep(0)

        shutdown_agent.assert_called_once_with()

    @patch.object(config, "checkpointer_provider", "memory")
    async def test_health_endpoint_returns_runtime_status(self):
        with TestClient(app) as client:
            response = client.get("/health")

        self.assertEqual(200, response.status_code)
        self.assertEqual("UP", response.json()["status"])
        self.assertTrue(response.json()["checkpointerReady"])

    @patch("app.main.delete_agent_checkpoint")
    @patch.object(config, "checkpointer_provider", "memory")
    async def test_delete_checkpoint_endpoint_deletes_thread(self, delete_agent_checkpoint):
        with TestClient(app) as client:
            response = client.delete("/agent/checkpoints/conv-delete")

        self.assertEqual(200, response.status_code)
        self.assertEqual({
            "conversation_id": "conv-delete",
            "deleted": True,
        }, response.json())
        delete_agent_checkpoint.assert_called_once_with("conv-delete")

    async def test_format_sse_event_uses_event_type_and_utf8_json_data(self):
        event_text = format_sse_event({
            "type": "answer_delta",
            "conversation_id": "conv-stream",
            "delta": "你好",
        })

        self.assertEqual(
            'event: answer_delta\ndata: {"type": "answer_delta", '
            '"conversation_id": "conv-stream", "delta": "你好"}\n\n',
            event_text,
        )

    @patch.object(config, "checkpointer_provider", "memory")
    async def test_chat_stream_endpoint_returns_sse_events(self):
        def fake_run_agent_stream(request, context):
            """模拟 ai-service Agent 流式事件，避免接口测试依赖真实 LLM。"""
            self.assertEqual(context.grant, "first-grant")
            self.assertNotIn("first-grant", request.model_dump_json())
            yield {
                "type": "step",
                "conversation_id": request.conversation_id,
                "node": "call_llm",
                "message": "生成回答",
            }
            yield {
                "type": "answer_delta",
                "conversation_id": request.conversation_id,
                "delta": "你好",
            }
            yield {
                "type": "completed",
                "conversation_id": request.conversation_id,
                "answer": "你好",
                "steps": ["生成回答"],
                "citations": [],
                "ticket_suggested": False,
            }

        with patch("app.main.run_agent_stream", fake_run_agent_stream):
            with TestClient(app) as client:
                response = client.post("/agent/chat/stream", headers={"X-Agent-Tool-Grant": "first-grant"}, json={
                    "conversation_id": "conv-stream",
                    "message": "你是谁？",
                })

        self.assertEqual(200, response.status_code)
        self.assertTrue(response.headers["content-type"].startswith("text/event-stream"))
        self.assertIn("event: step", response.text)
        self.assertIn("event: answer_delta", response.text)
        self.assertIn('"delta": "你好"', response.text)
        self.assertIn("event: completed", response.text)

    @patch.object(config, "checkpointer_provider", "memory")
    async def test_chat_resume_stream_endpoint_returns_sse_events(self):
        def fake_run_agent_resume_stream(request, context):
            """模拟人工确认后继续执行的 Agent 流式事件。"""
            self.assertEqual(context.grant, "resumed-grant")
            self.assertNotIn("resumed-grant", request.model_dump_json())
            yield {
                "type": "step",
                "conversation_id": request.conversation_id,
                "node": "execute_approved_action",
                "message": f"human_decision={request.resume['type']}",
            }
            yield {
                "type": "completed",
                "conversation_id": request.conversation_id,
                "answer": "工单已创建。",
                "steps": ["执行已确认操作"],
                "citations": [],
                "ticket_suggested": False,
            }

        with patch("app.main.run_agent_resume_stream", fake_run_agent_resume_stream):
            with TestClient(app) as client:
                response = client.post("/agent/chat/resume/stream", headers={"X-Agent-Tool-Grant": "resumed-grant"}, json={
                    "conversation_id": "conv-stream",
                    "resume": {"type": "approve"},
                })

        self.assertEqual(200, response.status_code)
        self.assertTrue(response.headers["content-type"].startswith("text/event-stream"))
        self.assertIn("event: step", response.text)
        self.assertIn("human_decision=approve", response.text)
        self.assertIn("event: completed", response.text)
