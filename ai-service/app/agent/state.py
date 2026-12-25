from typing import Annotated, Any, Required, TypedDict

from langchain_core.messages import AnyMessage
from langgraph.graph.message import add_messages

from app.config import config
from app.schemas import AgentChatRequest, KnowledgeContextItem, MultimodalAssetContextItem


class ConversationTurn(TypedDict):
    """用于检索路由和 query rewrite 的精简对话历史。"""

    user_message: str
    assistant_answer: str


def add_conversation_turns(
    current: list[ConversationTurn],
    updates: list[ConversationTurn],
) -> list[ConversationTurn]:
    """追加精简对话历史，并限制 checkpointer 中保存的轮数。"""
    return [*current, *updates][-config.rag_query_rewrite_history_limit:]


class AgentState(TypedDict, total=False):
    """LangGraph 工作流中逐步补充的状态。"""

    request: Required[AgentChatRequest]
    source_route: str
    route_origin: str
    visual_query: str
    tool_hint: str | None
    standalone_tool_request: bool
    should_retrieve: bool
    should_retrieve_multimodal: bool
    retrieval_route: str
    retrieval_reason: str
    retrieval_query: str
    knowledge_context: list[KnowledgeContextItem]
    multimodal_context: list[MultimodalAssetContextItem]
    recent_knowledge_context: list[KnowledgeContextItem]
    conversation_history: Annotated[list[ConversationTurn], add_conversation_turns]
    messages: Annotated[list[AnyMessage], add_messages]
    conversation_summary: str
    summary_message_count: int
    citations: list[str]
    answer: str
    ticket_suggested: bool
    steps: list[str]
    tool_rounds: int
    retrieval_error: str | None
    multimodal_retrieval_error: str | None
    error: str | None
    stream_answer_enabled: bool
    tool_observations: list[str]
    pending_human_action: dict[str, Any] | None
    human_decision: dict[str, Any] | None
