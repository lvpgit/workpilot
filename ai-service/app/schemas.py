from pydantic import BaseModel, Field


class AgentChatRequest(BaseModel):
    conversation_id: str = Field(min_length=1)
    message: str = Field(min_length=1)


class AgentChatResponse(BaseModel):
    conversation_id: str
    answer: str
    steps: list[str]
    citations: list[str]
    ticket_suggested: bool

