from functools import lru_cache
import logging
import re
from time import perf_counter
from unicodedata import normalize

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
    # 默认英文停用词和词干处理会误删 IT 等业务缩写。
    options = {"disable_stemmer": True} if config.sparse_embedding_model.lower() == "qdrant/bm25" else {}
    return SparseTextEmbedding(
        model_name=config.sparse_embedding_model,
        specific_model_path=config.sparse_embedding_model_path,
        **options,
    )


def tokenize_bm25(text: str) -> str:
    """将文档或查询切成空格分隔的 BM25 词项，保留缩写、数字和完整错误码。"""
    import jieba

    # 只切中文，避免把紧邻中文的 VPN、S2 等标识符拆开。
    parts = re.split(r"([\u3400-\u9fff]+)", normalize("NFKC", text).lower())
    tokens = []
    for index, part in enumerate(parts):
        if index % 2:
            tokens.extend(jieba.cut_for_search(part, HMM=False))
        else:
            # FastEmbed 会按连字符拆词；额外保留 pur_301，兼顾整码和分段匹配。
            tokens.extend(re.findall(r"\w+", part))
            tokens.extend(code.replace("-", "_") for code in re.findall(r"\w+(?:-\w+)+", part))
    return " ".join(tokens)


def embed_sparse_text(text: str, *, is_document: bool = False) -> SparseEmbeddingVector:
    """
    功能描述：将文本转换为 Qdrant sparse vector 需要的 indices 和 values。
    参数描述：text 为原文，默认编码查询，入库或重建索引时指定 is_document=True。
    返回值描述：返回稀疏向量结构。
    """
    normalized_text = text.strip()
    if not normalized_text:
        raise ValueError("稀疏向量化文本不能为空")

    started_at = perf_counter()
    if config.sparse_embedding_model.lower() == "qdrant/bm25":
        normalized_text = tokenize_bm25(normalized_text)
    model = get_sparse_embedding_model()
    # BM25 文档侧计算词频与长度权重；查询侧只编码词项，IDF 由 Qdrant 计算。
    encode = model.embed if is_document else model.query_embed
    sparse_vector = next(encode([normalized_text]))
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
    return embed_text(text), embed_sparse_text(text, is_document=True)
