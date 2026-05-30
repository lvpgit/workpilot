from functools import lru_cache
import logging
from time import perf_counter

from langchain.embeddings import init_embeddings

from app.config import config

logger = logging.getLogger(__name__)


@lru_cache(maxsize=1)  # 缓存嵌入模型实例，避免重复初始化
def get_embedding_model():
    return init_embeddings(
        provider=config.embedding_provider,
        model=config.embedding_model,
        api_key=config.openai_api_key,
        base_url=config.embedding_base_url,
    )


def embed_text(text: str) -> list[float]:
    """将文本转换为向量嵌入。"""
    normalized_text = text.strip()
    if not normalized_text:
        raise ValueError("向量化文本不能为空")

    started_at = perf_counter()
    embedding_model = get_embedding_model()
    embedding = embedding_model.embed_query(normalized_text)
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "查询向量生成完成，provider=%s，model=%s，向量维度=%s，耗时=%s ms",
        config.embedding_provider,
        config.embedding_model,
        len(embedding),
        elapsed_ms,
    )
    if not embedding:
        raise RuntimeError("Embedding 返回向量为空")
    return embedding
