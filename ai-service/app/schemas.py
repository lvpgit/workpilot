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



class AgentDerivedAttachment(BaseModel):
    """附件派生资源，例如视频关键帧图片。"""

    fileName: str = ""
    contentType: str = "UNKNOWN"
    modality: str = "unknown"
    objectKey: str = ""
    source: str = ""
    index: int = 0
    timestampSeconds: float = 0.0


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

class AgentChatRequest(BaseModel):
    conversation_id: str = Field(min_length=1)
    message: str = Field(min_length=1)
    attachments: list[AgentChatAttachment] = Field(default_factory=list)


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
