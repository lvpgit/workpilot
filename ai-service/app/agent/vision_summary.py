import logging
from time import perf_counter

from app.agent.llm_client import get_llm_model
from app.config import config
from app.schemas import VisionSummaryRequest

logger = logging.getLogger(__name__)

VISION_SUMMARY_SYSTEM_PROMPT = """你是企业知识库的视觉内容摘要器。
请根据图片内容生成客观、可检索、可审计的中文摘要。要求：
1. 优先描述图片中的关键对象、页面内容、截图状态、图表信息、错误提示、流程关系或业务含义。
2. 如果图片里有文字，概括重要文字，不要逐字抄录过长内容。
3. 如果无法判断具体业务含义，只描述你能确定看到的内容。
4. 不要编造图片中不存在的信息，不要输出 Markdown 标题。
5. 输出 1 到 4 句话，适合作为知识库检索文本。
"""


def summarize_image(request: VisionSummaryRequest) -> str:
    """调用支持图片输入的 LLM，为图片类附件生成可持久化的中文摘要。"""
    normalized_data_url = request.data_url.strip()
    if not normalized_data_url.startswith("data:image/"):
        raise ValueError("vision summary 仅支持 data:image/...;base64,... 输入")

    max_chars = request.max_chars or config.VISION_SUMMARY_MAX_CHARS
    max_chars = max(1, min(max_chars, config.VISION_SUMMARY_MAX_CHARS))
    started_at = perf_counter()
    response = get_llm_model().invoke([
        {"role": "system", "content": VISION_SUMMARY_SYSTEM_PROMPT},
        {
            "role": "user",
            "content": [
                {
                    "type": "text",
                    "text": _build_summary_instruction(request),
                },
                {
                    "type": "image_url",
                    "image_url": {"url": normalized_data_url},
                },
            ],
        },
    ])
    summary = _extract_response_text(response.content)[:max_chars].strip()
    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "Vision summary 生成完成，fileName=%s，source=%s，summaryChars=%s，elapsedMs=%s",
        request.file_name,
        request.source,
        len(summary),
        elapsed_ms,
    )
    return summary


def _build_summary_instruction(request: VisionSummaryRequest) -> str:
    """构建视觉摘要任务说明，补充文件名、来源和时间点等上下文。"""
    parts = [
        f"文件名：{request.file_name or '未命名图片'}",
        f"类型：{request.content_type or 'unknown'}",
    ]
    if request.source:
        parts.append(f"来源：{request.source}")
    if request.index:
        parts.append(f"序号：{request.index}")
    if request.timestamp_seconds is not None:
        parts.append(f"视频时间点：约 {request.timestamp_seconds:g} 秒")
    parts.append("请为这张图片生成知识库可检索摘要。")
    return "\n".join(parts)


def _extract_response_text(content: object) -> str:
    """从 LangChain message.content 中提取文本，兼容字符串和多块 content 格式。"""
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        chunks: list[str] = []
        for item in content:
            if isinstance(item, str):
                chunks.append(item)
            elif isinstance(item, dict):
                text = item.get("text")
                if isinstance(text, str):
                    chunks.append(text)
        return "\n".join(chunks).strip()
    return ""
