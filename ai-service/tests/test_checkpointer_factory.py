from contextlib import contextmanager
from unittest import TestCase
from unittest.mock import Mock, patch

from langgraph.checkpoint.memory import InMemorySaver

from app.agent.checkpointer_factory import (
    CHECKPOINT_ALLOWLIST,
    _describe_redis_target,
    open_configured_checkpointer,
)
from app.config import config


class CheckpointerFactoryTest(TestCase):
    @patch.object(config, "checkpointer_provider", "memory")
    def test_open_configured_checkpointer_creates_memory_saver(self):
        with open_configured_checkpointer() as checkpointer:
            self.assertIsInstance(checkpointer, InMemorySaver)

    @patch.object(config, "checkpointer_provider", "redis")
    @patch.object(config, "checkpoint_redis_url", "")
    def test_redis_requires_connection_url(self):
        """未设置连接地址时，不尝试使用默认 Redis 凭据。"""
        with self.assertRaisesRegex(ValueError, "CHECKPOINT_REDIS_URL"):
            with open_configured_checkpointer():
                self.fail("缺少 Redis 地址时不应创建 checkpointer")

    @patch("app.agent.checkpointer_factory.RedisSaver.from_conn_string")
    @patch.object(config, "checkpoint_refresh_on_read", True)
    @patch.object(config, "checkpoint_ttl_minutes", 10080)
    @patch.object(config, "checkpoint_redis_url", "redis://:secret@localhost:6380")
    @patch.object(config, "checkpointer_provider", "redis")
    def test_open_configured_checkpointer_sets_up_redis_saver(
        self,
        from_conn_string,
    ):
        redis_saver = Mock()
        checkpointer = Mock()
        redis_saver.with_allowlist.return_value = checkpointer

        @contextmanager
        def redis_context():
            yield redis_saver

        from_conn_string.return_value = redis_context()

        with open_configured_checkpointer() as result:
            self.assertIs(checkpointer, result)

        from_conn_string.assert_called_once_with(
            "redis://:secret@localhost:6380",
            ttl={
                "default_ttl": 10080,
                "refresh_on_read": True,
            },
        )
        redis_saver.with_allowlist.assert_called_once_with(CHECKPOINT_ALLOWLIST)
        checkpointer.setup.assert_called_once_with()

    def test_describe_redis_target_does_not_include_password(self):
        self.assertEqual(
            "redis.example.com:6380",
            _describe_redis_target("redis://user:secret@redis.example.com:6380/0"),
        )
