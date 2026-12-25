from urllib.parse import urlencode

from app.schemas import KnowledgeContextItem, MultimodalAssetContextItem

_TICKET_KEYWORDS = ["失败", "故障", "error", "failed", "异常"]


def should_suggest_ticket(message: str) -> bool:
    """判断当前问题是否包含需要人工介入倾向的关键词。"""
    lowered = message.lower()
    return any(keyword in lowered for keyword in _TICKET_KEYWORDS)


def build_steps(
    ticket_suggested: bool,
    *,
    source_route: str = "",
    route_origin: str = "",
    visual_query: str = "",
    tool_hint: str | None = None,
    retrieval_route: str = "",
    retrieval_reason: str = "",
    retrieval_query: str = "",
    retrieval_error: str | None = None,
    retrieval_observations: list[str] | None = None,
    tool_observations: list[str] | None = None,
) -> list[str]:
    """构建前端展示的执行步骤，并附带结构化检索观测信息。"""
    steps = [
        "识别用户意图",
        f"source_route={source_route or 'unknown'}",
        f"retrieval_route={retrieval_route or 'unknown'}",
    ]
    if route_origin:
        steps.append(f"route_origin={route_origin}")
    if tool_hint:
        steps.append(f"tool_hint={tool_hint}")
    if retrieval_reason:
        steps.append(f"retrieval_reason={retrieval_reason}")
    if retrieval_query:
        steps.append(f"retrieval_query={retrieval_query}")
    if visual_query and visual_query != retrieval_query:
        steps.append(f"visual_query={visual_query}")
    if retrieval_error:
        steps.append(f"retrieval_error={retrieval_error}")
    if retrieval_observations:
        steps.extend(retrieval_observations)
    if tool_observations:
        steps.extend(tool_observations)
    steps.extend([
        "基于知识片段或工具结果生成回答",
        "判断是否需要人工介入",
    ])
    if ticket_suggested:
        steps.append("建议转人工处理")
    return steps


def build_retrieval_observations(
    knowledge_context: list[KnowledgeContextItem],
    *,
    top_k: int,
    max_items: int = 5,
) -> list[str]:
    """构建 RAG 召回观测步骤，展示最终采用片段的分数、章节路径和预览。"""
    observations = [
        f"rag_top_k={top_k}",
        f"rag_final_count={len(knowledge_context)}",
    ]
    for index, item in enumerate(knowledge_context[:max_items], start=1):
        score = format_score(item.score)
        heading = item.heading_path or item.section_title or "无章节路径"
        preview = item.content.strip().replace("\n", " ")
        if len(preview) > 80:
            preview = preview[:80] + "..."
        observations.append(
            f"rag_hit_{index}=score:{score}; heading:{heading}; preview:{preview}"
        )
    return observations


def build_multimodal_retrieval_observations(
    multimodal_context: list[MultimodalAssetContextItem],
    *,
    error: str | None = None,
    max_items: int = 5,
) -> list[str]:
    """构建多模态资源召回观测步骤，展示命中数量、分数和资源摘要预览。"""
    observations = [
        f"multimodal_result_count={len(multimodal_context)}",
    ]
    if error:
        observations.append(f"multimodal_error={error}")
    for index, item in enumerate(multimodal_context[:max_items], start=1):
        score = format_score(item.score)
        location = ""
        if item.page_number is not None:
            location = f"; page:{item.page_number}"
        elif item.timestamp_seconds is not None:
            location = f"; time:{item.timestamp_seconds:.2f}s"
        preview = (item.vision_summary or "").strip().replace("\n", " ")
        if len(preview) > 80:
            preview = preview[:80] + "..."
        observations.append(
            f"multimodal_hit_{index}=score:{score}; file:{item.file_name or '未知文件'}{location}; preview:{preview}"
        )
    return observations


def build_fallback_answer(knowledge_context: list[KnowledgeContextItem]) -> str:
    """构建 LLM 或工具异常时的可解释降级回答。"""
    if not knowledge_context:
        return "LLM 服务暂时不可用，且当前没有检索到可用的知识片段。"

    preview = knowledge_context[0].content.strip().replace("\n", " ")
    if len(preview) > 180:
        preview = preview[:180] + "..."
    return (
        "LLM 服务暂时不可用。我已经检索到相关知识片段，"
        f"当前最相关内容为：{preview}"
    )


def build_citations(knowledge_context: list[KnowledgeContextItem]) -> list[str]:
    """根据知识片段生成前端可解析的引用 URI 列表。"""
    return [format_citation(item) for item in knowledge_context]


def format_citation(item: KnowledgeContextItem) -> str:
    """将单条知识片段格式化为 knowledge:// 引用 URI。"""
    preview = item.content.strip().replace("\n", " ")
    if len(preview) > 120:
        preview = preview[:120] + "..."
    query = urlencode({
        "score": format_score(item.score),
        "title": item.document_title or "",
        "fileName": item.file_name or "",
        "sectionTitle": item.section_title or "",
        "headingPath": item.heading_path or "",
        "preview": preview,
    })
    return f"knowledge://document/{item.document_id}/chunk/{item.chunk_id}?{query}"


def format_score(score: float | None) -> str:
    """格式化引用相似度分数，缺失时返回 unknown。"""
    if score is None:
        return "unknown"
    return f"{score:.4f}"
