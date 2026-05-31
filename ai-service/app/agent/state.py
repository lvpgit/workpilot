from typing import Annotated, Required, TypedDict

from langchain_core.messages import AnyMessage
from langgraph.graph.message import add_messages

from app.schemas import AgentChatRequest, KnowledgeContextItem


class AgentState(TypedDict, total=False):
    """LangGraph 工作流中逐步补充的状态。"""

    request: Required[AgentChatRequest]
    should_retrieve: bool
    retrieval_reason: str
    knowledge_context: list[KnowledgeContextItem]
    messages: Annotated[list[AnyMessage], add_messages]
    citations: list[str]
    answer: str
    ticket_suggested: bool
    steps: list[str]
    tool_rounds: int
    retrieval_error: str | None
    error: str | None
