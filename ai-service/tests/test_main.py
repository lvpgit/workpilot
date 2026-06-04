import asyncio
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.config import config
from app.main import app, lifespan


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
