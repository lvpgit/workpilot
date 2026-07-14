from typing import Any

from pydantic import BaseModel, Field


class KnowledgeContextItem(BaseModel):
    document_id: int | None = None
    document_version_id: int | None = None
    version_no: int | None = None
    document_title: str | None = None
    file_name: str | None = None
    chunk_id: int | None = None
    chunk_index: int | None = None
    chunk_type: str | None = None
    section_title: str | None = None
    heading_path: str | None = None
    content: str
    char_count: int | None = None
    start_offset: int | None = None
    end_offset: int | None = None
    prev_chunk_index: int | None = None
    next_chunk_index: int | None = None
    score: float | None = None
    lexical_score: float | None = None
    hybrid_score: float | None = None
    retrieval_source: str | None = None
    rerank_score: float | None = None


class SparseEmbeddingVector(BaseModel):
    """稀疏向量结构，用于写入 Qdrant sparse vector 字段。"""

    indices: list[int]
    values: list[float]


class KnowledgeEmbeddingRequest(BaseModel):
    """知识片段向量化请求，供后端索引流程调用。"""

    text: str = Field(min_length=1)


class KnowledgeEmbeddingResponse(BaseModel):
    """知识片段向量化响应，包含 dense 和 sparse 两种向量。"""

    dense: list[float]
    sparse: SparseEmbeddingVector


class VisionSummaryRequest(BaseModel):
    """图片类附件摘要请求，dataUrl 使用 data:image/...;base64,... 形式传输。"""

    file_name: str = ""
    content_type: str = "image/png"
    data_url: str = Field(min_length=1)
    source: str = ""
    index: int = 0
    timestamp_seconds: float | None = None
    max_chars: int | None = None


class VisionSummaryResponse(BaseModel):
    """图片类附件摘要响应；summary 为空表示未得到可用视觉摘要。"""

    summary: str


class MultimodalImageEmbeddingRequest(BaseModel):
    """图片多模态向量化请求，dataUrl 使用 data:image/...;base64,... 形式传输。"""

    file_name: str = ""
    content_type: str = "image/png"
    data_url: str = Field(min_length=1)


class MultimodalTextEmbeddingRequest(BaseModel):
    """文本多模态向量化请求，用于文搜图时生成与图片向量对齐的 query 向量。"""

    text: str = Field(min_length=1)


class MultimodalEmbeddingResponse(BaseModel):
    """多模态向量化响应，返回对齐空间中的 dense 向量和模型元数据。"""

    vector: list[float]
    model: str
    dimension: int


class MultimodalAssetContextItem(BaseModel):
    """历史多模态附件资源检索结果，用于把图片、PDF 页面图或视频帧摘要拼入 Agent 上下文。"""

    attachment_id: int | None = None
    run_id: int | None = None
    conversation_id: str | None = None
    file_name: str | None = None
    content_type: str | None = None
    object_key: str | None = None
    source: str | None = None
    source_type: str | None = None
    page_number: int | None = None
    timestamp_seconds: float | None = None
    vision_summary: str | None = None
    score: float | None = None


class AgentDerivedAttachment(BaseModel):
    """附件派生资源，例如视频关键帧图片。"""

    fileName: str = ""
    contentType: str = "UNKNOWN"
    modality: str = "unknown"
    objectKey: str = ""
    source: str = ""
    index: int = 0
    timestampSeconds: float = 0.0
    visionSummary: str = ""


class AgentChatAttachment(BaseModel):
    """单轮聊天附件上下文，由后端解析文件后透传给 Agent 使用。"""

    fileName: str = ""
    contentType: str = "UNKNOWN"
    modality: str = "unknown"
    objectKey: str = ""
    contentText: str = ""
    fileSize: int = 0
    charCount: int = 0
    truncated: bool = False
    status: str = "unknown"
    errorMessage: str = ""
    derivedAttachments: list[AgentDerivedAttachment] = Field(default_factory=list)
    visionSummary: str = ""

class AgentChatRequest(BaseModel):
    conversation_id: str = Field(min_length=1)
    message: str = Field(min_length=1)
    attachments: list[AgentChatAttachment] = Field(default_factory=list)
    owner_username: str = ""


class AgentResumeRequest(BaseModel):
    """前端确认人工审批后，用于恢复指定 LangGraph thread 执行的请求。"""

    conversation_id: str = Field(min_length=1)
    resume: dict[str, Any]


class AgentChatResponse(BaseModel):
    conversation_id: str
    answer: str
    steps: list[str]
    citations: list[str]
    ticket_suggested: bool
