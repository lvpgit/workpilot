from dataclasses import dataclass, replace
from typing import Any, Literal

AttachmentModality = Literal["text", "document", "image", "audio", "video", "unknown"]


@dataclass(frozen=True)
class AttachmentContext:
    """Agent 内部统一附件上下文，屏蔽后端 DTO 和具体文件类型差异。"""

    file_name: str
    content_type: str
    modality: AttachmentModality
    object_key: str
    content_text: str = ""
    file_size: int = 0
    char_count: int = 0
    truncated: bool = False
    image_url: str | None = None
    transcript: str | None = None
    visual_summary: str | None = None
    status: str = "unknown"
    error_message: str = ""


SUPPORTED_MODALITIES: set[str] = {"text", "document", "image", "audio", "video", "unknown"}
IMAGE_CONTENT_TYPES = {"image/png", "image/jpeg", "image/jpg", "image/webp"}
IMAGE_EXTENSIONS = (".png", ".jpg", ".jpeg", ".webp")


def build_attachment_contexts(attachments: list[Any] | None) -> list[AttachmentContext]:
    """将请求附件 DTO 转换为 Agent 内部统一 AttachmentContext 列表。"""
    if not attachments:
        return []
    contexts: list[AttachmentContext] = []
    for attachment in attachments:
        contexts.append(build_attachment_context(attachment))
        contexts.extend(build_derived_attachment_contexts(attachment))
    return contexts


def build_derived_attachment_contexts(attachment: Any) -> list[AttachmentContext]:
    """将附件派生资源转换为独立上下文；视频关键帧会作为 image 输入进入 Vision 模型。"""
    derived_items = getattr(attachment, "derivedAttachments", None) or []
    contexts: list[AttachmentContext] = []
    for derived in derived_items:
        file_name = str(getattr(derived, "fileName", "") or "")
        content_type = str(getattr(derived, "contentType", "UNKNOWN") or "UNKNOWN")
        source = str(getattr(derived, "source", "") or "")
        index = int(getattr(derived, "index", 0) or 0)
        timestamp_seconds = float(getattr(derived, "timestampSeconds", 0.0) or 0.0)
        display_name = file_name
        if source:
            display_name = f"{file_name}（来源：{source}，序号：{index}，约 {timestamp_seconds:g} 秒）"
        modality = normalize_modality(
            getattr(derived, "modality", None),
            file_name=file_name,
            content_type=content_type,
        )
        contexts.append(AttachmentContext(
            file_name=display_name,
            content_type=content_type,
            modality=modality,
            object_key=str(getattr(derived, "objectKey", "") or ""),
            visual_summary=str(getattr(derived, "visionSummary", "") or ""),
            status="derived",
        ))
    return contexts

def build_attachment_context(attachment: Any) -> AttachmentContext:
    """将单个请求附件 DTO 转换为 AttachmentContext，并根据 MIME/扩展名兜底识别模态。"""
    file_name = str(getattr(attachment, "fileName", "") or "")
    content_type = str(getattr(attachment, "contentType", "UNKNOWN") or "UNKNOWN")
    modality = normalize_modality(
        getattr(attachment, "modality", None),
        file_name=file_name,
        content_type=content_type,
    )
    content_text = str(getattr(attachment, "contentText", "") or "")
    return AttachmentContext(
        file_name=file_name,
        content_type=content_type,
        modality=modality,
        object_key=str(getattr(attachment, "objectKey", "") or ""),
        content_text=content_text,
        file_size=max(int(getattr(attachment, "fileSize", 0) or 0), 0),
        char_count=max(int(getattr(attachment, "charCount", 0) or 0), len(content_text)),
        truncated=bool(getattr(attachment, "truncated", False)),
        visual_summary=str(getattr(attachment, "visionSummary", "") or ""),
        status=str(getattr(attachment, "status", "unknown") or "unknown"),
        error_message=str(getattr(attachment, "errorMessage", "") or ""),
    )


def normalize_modality(modality: Any, *, file_name: str, content_type: str) -> AttachmentModality:
    """归一化附件模态；旧请求没有 modality 时根据 MIME 和扩展名推断。"""
    normalized = str(modality or "").strip().lower()
    if normalized in SUPPORTED_MODALITIES:
        return normalized  # type: ignore[return-value]

    lower_content_type = content_type.lower()
    lower_file_name = file_name.lower()
    if lower_content_type in IMAGE_CONTENT_TYPES or lower_file_name.endswith(IMAGE_EXTENSIONS):
        return "image"
    if lower_content_type.startswith("audio/"):
        return "audio"
    if lower_content_type.startswith("video/"):
        return "video"
    if lower_content_type.startswith("text/"):
        return "text"
    if content_type and content_type != "UNKNOWN":
        return "document"
    return "unknown"


def text_like_attachment_contexts(contexts: list[AttachmentContext]) -> list[AttachmentContext]:
    """筛选已经带有文本内容、可直接拼入提示词的附件上下文。"""
    return [context for context in contexts if context.content_text.strip()]


def image_attachment_contexts(contexts: list[AttachmentContext]) -> list[AttachmentContext]:
    """筛选图片附件上下文，后续用于构建多模态 image 输入。"""
    return [context for context in contexts if context.modality == "image"]


def with_image_url(context: AttachmentContext, image_url: str) -> AttachmentContext:
    """返回带 image_url 的新 AttachmentContext，保持原上下文对象不可变。"""
    return replace(context, image_url=image_url)


def image_input_contexts(contexts: list[AttachmentContext]) -> list[AttachmentContext]:
    """筛选已经带 image_url、可直接传给多模态模型的图片上下文。"""
    return [context for context in contexts if context.modality == "image" and bool(context.image_url)]


def format_text_attachment_contexts(contexts: list[AttachmentContext]) -> str:
    """格式化文本类附件内容，让 LLM 明确这些内容只属于当前轮问题。"""
    sections = ["本轮用户上传的附件内容如下，仅用于回答当前问题，不要把附件内容当作长期记忆："]
    for index, context in enumerate(contexts, start=1):
        truncated = "是" if context.truncated else "否"
        sections.append(
            "\n".join([
                f"[附件 {index}]",
                f"文件名：{context.file_name}",
                f"类型：{context.content_type}",
                f"模态：{context.modality}",
                f"原始字符数：{context.char_count}，是否截断：{truncated}",
                f"处理状态：{context.status}",
                "内容：",
                context.content_text.strip(),
            ])
        )
    return "\n\n".join(sections)


def format_image_attachment_placeholders(contexts: list[AttachmentContext]) -> str:
    """格式化图片附件说明；带 image_url 的图片会同时作为多模态输入发送给模型。"""
    if not contexts:
        return ""
    lines = ["当前消息包含图片、视频关键帧、PDF 页面图或历史视觉资源；如果消息中包含对应 image_url，请基于图片内容回答，不要仅凭文件名推断图片内容："]
    for index, context in enumerate(contexts, start=1):
        input_status = "已附加 image_url" if context.image_url else "未获取到 image_url"
        summary = context.visual_summary.strip()
        line = f"[图片 {index}] 文件名：{context.file_name}，类型：{context.content_type}，对象存储Key：{context.object_key}，状态：{input_status}"
        if summary:
            line += f"\n视觉摘要：{summary}"
        lines.append(line)
    return "\n".join(lines)


def build_multimodal_user_content(text: str, image_contexts: list[AttachmentContext]) -> str | list[dict[str, Any]]:
    """构建 LangChain/OpenAI-compatible 用户消息 content，存在图片输入时返回多模态列表。"""
    image_inputs = image_input_contexts(image_contexts)
    if not image_inputs:
        return text

    content: list[dict[str, Any]] = [{"type": "text", "text": text}]
    for index, context in enumerate(image_inputs, start=1):
        content.append({
            "type": "text",
            "text": f"下面是图片 {index}：{context.file_name or '未命名图片'}（{context.content_type}）。",
        })
        content.append({
            "type": "image_url",
            "image_url": {"url": context.image_url},
        })
    return content
