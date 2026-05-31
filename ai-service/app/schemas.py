from pydantic import BaseModel, Field


class KnowledgeContextItem(BaseModel):
    document_id: int | None = None
    document_title: str | None = None
    file_name: str | None = None
    chunk_id: int | None = None
    chunk_index: int | None = None
    content: str
    char_count: int | None = None
    score: float | None = None
    rerank_score: float | None = None


class AgentChatRequest(BaseModel):
    conversation_id: str = Field(min_length=1)
    message: str = Field(min_length=1)
    knowledge_context: list[KnowledgeContextItem] = Field(default_factory=list)


class AgentChatResponse(BaseModel):
    conversation_id: str
    answer: str
    steps: list[str]
    citations: list[str]
    ticket_suggested: bool
