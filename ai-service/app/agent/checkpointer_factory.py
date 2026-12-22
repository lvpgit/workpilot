import logging
from contextlib import AbstractContextManager, contextmanager
from threading import Lock
from time import perf_counter
from typing import Iterator
from urllib.parse import urlsplit

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.checkpoint.redis import RedisSaver
from langgraph.checkpoint.serde.jsonplus import JsonPlusSerializer

from app.config import config

logger = logging.getLogger(__name__)

CHECKPOINT_ALLOWLIST = [
    ("app.schemas", "AgentChatRequest"),
    ("app.schemas", "KnowledgeContextItem"),
]

_checkpointer_ready = config.checkpointer_provider == "memory"
_checkpointer_ready_lock = Lock()


def build_checkpoint_serializer() -> JsonPlusSerializer:
    """构建进程内 checkpointer 使用的受限序列化器。"""
    return JsonPlusSerializer(allowed_msgpack_modules=CHECKPOINT_ALLOWLIST)


def create_memory_checkpointer() -> InMemorySaver:
    """创建适用于本地开发和单元测试的进程内 checkpointer。"""
    return InMemorySaver(serde=build_checkpoint_serializer())


def is_checkpointer_ready() -> bool:
    with _checkpointer_ready_lock:
        return _checkpointer_ready


def set_checkpointer_ready(ready: bool) -> None:
    global _checkpointer_ready
    with _checkpointer_ready_lock:
        _checkpointer_ready = ready


def _describe_redis_target(redis_url: str) -> str:
    parsed_url = urlsplit(redis_url)
    host = parsed_url.hostname or "unknown"
    port = parsed_url.port or 6379
    return f"{host}:{port}"

# 上下文管理器主要用来 进入时申请或准备，退出时无条件清理或恢复
@contextmanager # 作用：将函数返回function'转为一个context manager，使其可以在with语句中使用
def open_configured_checkpointer() -> Iterator[BaseCheckpointSaver]:
    """按配置创建 checkpointer，并管理其连接生命周期。"""
    if config.checkpointer_provider == "memory":
        logger.info("初始化 LangGraph checkpointer，provider=memory")
        yield create_memory_checkpointer()  # 执行到这里会将yield后面内容返回
        return

    if not config.checkpoint_redis_url.strip():
        raise ValueError("使用 Redis 保存会话时必须配置 CHECKPOINT_REDIS_URL")

    ttl = {
        "default_ttl": config.checkpoint_ttl_minutes,
        "refresh_on_read": config.checkpoint_refresh_on_read,
    }
    redis_target = _describe_redis_target(config.checkpoint_redis_url)
    logger.info(
        "初始化 LangGraph checkpointer，provider=redis，target=%s，ttlMinutes=%s，refreshOnRead=%s",
        redis_target,
        config.checkpoint_ttl_minutes,
        config.checkpoint_refresh_on_read,
    )
    started_at = perf_counter()
    with RedisSaver.from_conn_string(
        config.checkpoint_redis_url,
        ttl=ttl,
    ) as redis_saver:
        checkpointer = redis_saver.with_allowlist(CHECKPOINT_ALLOWLIST)
        checkpointer.setup()
        logger.info(
            "Redis checkpointer setup 完成，target=%s，耗时Ms=%.2f",
            redis_target,
            (perf_counter() - started_at) * 1000,
        )
        yield checkpointer


CheckpointerContext = AbstractContextManager[BaseCheckpointSaver]
