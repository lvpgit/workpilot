from functools import lru_cache
import logging
from time import perf_counter

from langchain.chat_models import init_chat_model

from app.agent.tool_executor import execute_tool_calls, list_tools, preflight_tool_calls
from app.config import config
from app.schemas import KnowledgeContextItem, MultimodalAssetContextItem

logger = logging.getLogger(__name__)

SYSTEM_PROMPT = """你是企业内部知识库助手。
请优先根据提供的知识片段或工具结果回答用户问题，并遵循以下规则：
1. 如果问题需要实时信息，并且存在适用工具，优先调用工具获取结果。
2. 回答企业内部制度、流程、业务规则、排障步骤等事实问题时，只使用知识片段或工具结果中明确存在的信息，不要编造原因、步骤或结论。
3. 如果用户是在问候、询问你是谁、自我介绍、表达偏好，或围绕当前/历史对话做普通交流，可以直接自然回应，不要因为没有知识片段就拒答。
4. 如果问题确实需要企业知识库或实时工具结果，但知识片段和工具结果都不足以回答，明确说明当前信息不足。
5. 回答应简洁、清晰，并优先给出可执行的处理建议。
6. 不要生成引用链接或引用编号，引用来源由系统单独处理。
"""


@lru_cache(maxsize=2)
def get_llm_model(*, model: str | None = None):
    """按模型名缓存并返回聊天客户端；不传 model 时沿用 Agent 配置，评测可单独指定型号。"""
    return init_chat_model(
        model_provider=config.llm_provider,
        model=config.llm_model if model is None else model,
        api_key=config.openai_api_key,
        base_url=config.openai_base_url,
    )


def answer(
    message: str,
    knowledge_context: list[KnowledgeContextItem],
    multimodal_context: list[MultimodalAssetContextItem] | None = None,
) -> str:
    """直接调用 LLM 生成回答，主要保留给非 LangGraph 调试路径使用。"""
    normalized_message = message.strip()
    if not normalized_message:
        raise ValueError("用户问题不能为空")

    started_at = perf_counter()
    try:
        messages = [
            {"role": "system", "content": SYSTEM_PROMPT},
            {
                "role": "user",
                "content": build_user_prompt(normalized_message, knowledge_context, multimodal_context or []),
            },
        ]
        llm_with_tools = get_llm_model().bind_tools(list_tools())
        response = llm_with_tools.invoke(messages)
        if response.tool_calls:
            denial = preflight_tool_calls(response.tool_calls)
            if denial:
                return denial
            logger.info("LLM 调用成功，执行工具调用")
            tool_messages = execute_tool_calls(response.tool_calls)
            response = llm_with_tools.invoke([*messages, response, *tool_messages])
    except Exception as error:
        elapsed_ms = round((perf_counter() - started_at) * 1000)
        logger.warning(
            "LLM 调用失败，provider=%s，model=%s，知识片段数=%s，耗时=%s ms，异常类型=%s",
            config.llm_provider,
            config.llm_model,
            len(knowledge_context),
            elapsed_ms,
            type(error).__name__,
        )
        raise

    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "LLM 调用成功，provider=%s，model=%s，知识片段数=%s，耗时=%s ms",
        config.llm_provider,
        config.llm_model,
        len(knowledge_context),
        elapsed_ms,
    )

    content = response.content
    if not isinstance(content, str) or not content.strip():
        raise RuntimeError("LLM 返回内容为空")
    return content.strip()


def build_user_prompt(
    message: str,
    knowledge_context: list[KnowledgeContextItem],
    multimodal_context: list[MultimodalAssetContextItem] | None = None,
) -> str:
    """构造最终用户提示词，合并文本知识片段和历史视觉资源摘要。"""
    context_text = build_context_text(knowledge_context)
    multimodal_context_text = build_multimodal_context_text(multimodal_context or [])
    return f"""用户问题：
{message}

知识片段：
{context_text}

历史视觉资源：
{multimodal_context_text}"""


def build_context_text(knowledge_context: list[KnowledgeContextItem]) -> str:
    """格式化知识库检索片段。"""
    if not knowledge_context:
        return "未检索到相关知识片段。"

    return "\n\n".join(
        format_context_item(index, item)
        for index, item in enumerate(knowledge_context, start=1)
    )


def format_context_item(index: int, item: KnowledgeContextItem) -> str:
    """格式化单条知识库检索片段。"""
    lines = [
        f"[来源 {index}]",
        f"文档：{item.document_title or '未知文档'}",
        f"文件：{item.file_name or '未知文件'}",
        f"片段：{item.chunk_index if item.chunk_index is not None else '未知'}",
    ]
    if item.heading_path:
        lines.append(f"章节路径：{item.heading_path}")
    elif item.section_title:
        lines.append(f"章节：{item.section_title}")
    lines.append(f"内容：{item.content.strip()}")
    return "\n".join(lines)


def build_multimodal_context_text(multimodal_context: list[MultimodalAssetContextItem]) -> str:
    """格式化历史图片、PDF 页面图或视频帧检索结果。"""
    if not multimodal_context:
        return "未检索到相关历史视觉资源。"

    return "\n\n".join(
        format_multimodal_context_item(index, item)
        for index, item in enumerate(multimodal_context, start=1)
    )


def format_multimodal_context_item(index: int, item: MultimodalAssetContextItem) -> str:
    """格式化单条历史视觉资源检索结果，优先暴露摘要而不是对象存储地址。"""
    lines = [
        f"[历史视觉资源 {index}]",
        f"文件：{item.file_name or '未知文件'}",
        f"来源：{item.source or item.source_type or '未知来源'}",
    ]
    if item.page_number is not None:
        lines.append(f"页码：{item.page_number}")
    if item.timestamp_seconds is not None:
        lines.append(f"视频时间点：{item.timestamp_seconds:.2f} 秒")
    if item.score is not None:
        lines.append(f"相似度：{item.score:.4f}")
    summary = (item.vision_summary or "").strip()
    lines.append(f"视觉摘要：{summary or '该资源暂无视觉摘要。'}")
    return "\n".join(lines)


if __name__ == "__main__":
    res = answer("现在北京是几点钟？", [])
    print(res)
