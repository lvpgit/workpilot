import logging
from functools import lru_cache
from math import exp

from pydantic import BaseModel, Field

from app.agent.llm_client import get_llm_model
from app.config import config
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)


class RerankItem(BaseModel):
    """功能描述：定义单个候选知识片段的重排序评分。"""

    index: int = Field(ge=0, description="候选知识片段编号")
    score: float = Field(ge=0, le=1, description="候选片段对用户问题的回答相关度")


class RerankResponse(BaseModel):
    """功能描述：定义重排序模型返回的候选片段评分列表。"""

    items: list[RerankItem]


def rerank_knowledge(
    query: str,
    candidates: list[KnowledgeContextItem],
    top_n: int | None = None,
    score_threshold: float | None = None,
) -> list[KnowledgeContextItem]:
    """
    功能描述：使用大模型对向量召回候选片段进行精排和相关度过滤。
    参数描述：query 为用户问题，candidates 为候选片段，top_n 为最大返回数量，score_threshold 为最低重排序分数。
    返回值描述：返回按照重排序分数降序排列且满足最低相关度要求的知识片段。
    """
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("重排序问题不能为空")
    if not candidates:
        return []

    limit = config.rag_rerank_top_n if top_n is None else top_n
    threshold = (
        config.rag_rerank_score_threshold
        if score_threshold is None
        else score_threshold
    )
    if limit <= 0:
        raise ValueError("重排序返回数量必须大于 0")
    if not 0 <= threshold <= 1:
        raise ValueError("重排序相似度阈值必须在 0 到 1 之间")

    # 使用结构化输出约束重排序评分格式，避免依赖自由文本解析。
    rerank_llm = get_llm_model().with_structured_output(RerankResponse)
    response = rerank_llm.invoke([
        {
            "role": "system",
            "content": """你负责对企业知识库候选片段进行重排序。
请判断每个候选片段是否能够直接帮助回答用户问题，并给出 0 到 1 之间的相关度分数。
只评价候选片段与问题的回答相关性，不要回答用户问题。
必须返回每个候选片段的编号和分数。""",
        },
        {
            "role": "user",
            "content": build_rerank_prompt(normalized_query, candidates),
        },
    ])

    # 将模型评分映射回候选片段，同时忽略越界编号和低相关度片段。
    scores_by_index = {
        item.index: item.score
        for item in response.items
        if item.index < len(candidates)
    }
    reranked_results = [
        candidate.model_copy(update={"rerank_score": scores_by_index[index]})
        for index, candidate in enumerate(candidates)
        if scores_by_index.get(index, -1) >= threshold
    ]
    reranked_results.sort(
        key=lambda item: item.rerank_score or 0,
        reverse=True,
    )
    logger.info(
        "RAG 重排序完成，候选数=%s，保留数=%s，最低分数=%s，topN=%s",
        len(candidates),
        len(reranked_results[:limit]),
        threshold,
        limit,
    )
    return reranked_results[:limit]


def rerank_knowledge_with_model(
    query: str,
    candidates: list[KnowledgeContextItem],
    top_n: int | None = None,
    score_threshold: float | None = None,
) -> list[KnowledgeContextItem]:
    """
    功能描述：使用本地专业 reranker 模型对候选知识片段进行精排。
    参数描述：query 为用户问题，candidates 为候选片段，top_n 为最大返回数量，score_threshold 为兼容参数，模型精排阶段不使用固定阈值过滤。
    返回值描述：返回按照模型相关度分数降序排列后的前 top_n 个知识片段。
    """
    normalized_query = query.strip()
    if not normalized_query:
        raise ValueError("重排序问题不能为空")
    if not candidates:
        return []

    limit = config.rag_rerank_top_n if top_n is None else top_n
    if limit <= 0:
        raise ValueError("重排序返回数量必须大于 0")

    passages = [build_model_rerank_passage(item) for item in candidates]
    pairs = [[normalized_query, passage] for passage in passages]
    scores = compute_model_rerank_scores(pairs)
    reranked_results = [
        candidate.model_copy(update={"rerank_score": score})
        for candidate, score in zip(candidates, scores, strict=False)
    ]
    reranked_results.sort(
        key=lambda item: item.rerank_score or 0,
        reverse=True,
    )
    logger.info(
        "RAG 本地模型重排序完成，provider=model，model=%s，候选数=%s，返回数=%s，topN=%s",
        config.rag_rerank_model_path or config.rag_rerank_model,
        len(candidates),
        len(reranked_results[:limit]),
        limit,
    )
    return reranked_results[:limit]


def compute_model_rerank_scores(pairs: list[list[str]]) -> list[float]:
    """
    功能描述：调用本地 reranker 模型计算 query-passage 成对相关度分数。
    参数描述：pairs 为由 query 和 passage 组成的二维列表。
    返回值描述：返回归一化到 0 到 1 区间的相关度分数列表。
    """
    if not pairs:
        return []
    reranker = get_local_reranker()
    try:
        raw_scores = reranker.compute_score(pairs, normalize=True)
    except TypeError:
        # 为什么抛出 TypeError 错误呢？可能是因为某些版本的 FlagEmbedding 模型不支持 normalize 参数，或者返回的分数格式不一致。
        # 为什么调用sigmoid 函数？因为 FlagEmbedding 模型返回的分数范围是 0 到 1，但是 FlagEmbedding 模型本身并不支持归一化。
        # 所以这里调用 sigmoid 函数将分数映射到 0 到 1 区间。
        raw_scores = reranker.compute_score(pairs)
        return [sigmoid(float(score)) for score in ensure_score_list(raw_scores)]
    return [float(score) for score in ensure_score_list(raw_scores)]


@lru_cache(maxsize=1)
def get_local_reranker():
    """
    功能描述：懒加载并缓存本地 FlagEmbedding reranker 模型。
    参数描述：无。
    返回值描述：返回可执行 compute_score 的本地 reranker 实例。
    """
    model_name_or_path = config.rag_rerank_model_path or config.rag_rerank_model
    if not model_name_or_path.strip():
        raise ValueError("RAG_RERANK_MODEL 或 RAG_RERANK_MODEL_PATH 不能为空")
    try:
        from FlagEmbedding import FlagReranker
    except ImportError as error:
        raise RuntimeError(
            "本地 reranker 需要安装 FlagEmbedding，请先安装 ai-service requirements.txt"
        ) from error

    logger.info("加载本地 RAG reranker 模型：%s", model_name_or_path)
    return FlagReranker(model_name_or_path, use_fp16=False)


def build_model_rerank_passage(item: KnowledgeContextItem) -> str:
    """
    功能描述：构建专业 reranker 模型的候选片段输入文本。
    参数描述：item 为待评分的知识片段。
    返回值描述：返回包含文档标题、章节路径、片段标题和正文的 passage 文本。
    """
    parts = [
        f"文档标题：{item.document_title}" if item.document_title else "",
        f"文件名：{item.file_name}" if item.file_name else "",
        f"章节路径：{item.heading_path}" if item.heading_path else "",
        f"片段标题：{item.section_title}" if item.section_title else "",
        f"片段内容：{item.content.strip()}",
    ]
    passage = "\n".join(part for part in parts if part)
    return passage[:config.rag_rerank_passage_max_chars]


def ensure_score_list(scores) -> list[float]:
    """
    功能描述：将 reranker 返回的单值、数组或列表统一转换为浮点数列表。
    参数描述：scores 为模型返回的原始分数。
    返回值描述：返回浮点数列表。
    """
    if isinstance(scores, (int, float)):
        return [float(scores)]
    if hasattr(scores, "tolist"):
        scores = scores.tolist()
    return [float(score) for score in scores]


def sigmoid(value: float) -> float:
    """
    功能描述：将未归一化的模型 logit 分数转换到 0 到 1 区间。
    参数描述：value 为模型输出的原始分数。
    返回值描述：返回 sigmoid 归一化后的分数。
    """
    if value >= 0:
        return 1 / (1 + exp(-value))
    exp_value = exp(value)
    return exp_value / (1 + exp_value)


def build_rerank_prompt(
    query: str,
    candidates: list[KnowledgeContextItem],
) -> str:
    """
    功能描述：构建 RAG 重排序模型需要的用户问题和候选片段文本。
    参数描述：query 为用户问题，candidates 为待评分的候选知识片段。
    返回值描述：返回用于调用重排序模型的提示词文本。
    """
    # 为每个候选片段分配稳定编号，便于将结构化评分映射回原始片段。
    candidate_text = "\n\n".join(
        "\n".join([
            f"[候选 {index}]",
            f"文档：{item.document_title or '未知文档'}",
            f"文件：{item.file_name or '未知文件'}",
            f"内容：{item.content.strip()}",
        ])
        for index, item in enumerate(candidates)
    )
    return f"""用户问题：
{query}

候选知识片段：
{candidate_text}"""
