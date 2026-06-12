from functools import lru_cache
import logging
from time import perf_counter

from fastembed import SparseTextEmbedding
from langchain.embeddings import init_embeddings

from app.config import config
from app.schemas import SparseEmbeddingVector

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


@lru_cache(maxsize=1)
def get_sparse_embedding_model() -> SparseTextEmbedding:
    """
    功能描述：加载 FastEmbed sparse embedding 模型。
    返回值描述：返回可复用的 sparse embedding 模型实例。
    """
    return SparseTextEmbedding(
        model_name=config.sparse_embedding_model,
        specific_model_path=config.sparse_embedding_model_path,
    )


def embed_sparse_text(text: str) -> SparseEmbeddingVector:
    """
    功能描述：将文本转换为 Qdrant sparse vector 需要的 indices 和 values。
    参数描述：text 为待向量化文本。
    返回值描述：返回稀疏向量结构。
    """
    normalized_text = text.strip()
    if not normalized_text:
        raise ValueError("稀疏向量化文本不能为空")

    started_at = perf_counter()
    sparse_vector = next(get_sparse_embedding_model().embed([normalized_text]))
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    indices = sparse_vector.indices.tolist()
    values = sparse_vector.values.tolist()
    logger.info(
        "稀疏向量生成完成，model=%s，非零维度=%s，耗时=%s ms",
        config.sparse_embedding_model,
        len(indices),
        elapsed_ms,
    )
    if not indices or not values:
        raise RuntimeError("Sparse embedding 返回向量为空")
    return SparseEmbeddingVector(indices=indices, values=values)


def embed_knowledge_text(text: str) -> tuple[list[float], SparseEmbeddingVector]:
    """
    功能描述：为知识片段同时生成 dense embedding 和 sparse embedding。
    参数描述：text 为知识片段索引文本。
    返回值描述：返回 dense 向量和 sparse 向量。
    """
    return embed_text(text), embed_sparse_text(text)
