import logging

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
