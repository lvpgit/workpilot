import logging

from langchain_core.messages import AIMessage,SystemMessage,HumanMessage
from pydantic import BaseModel, Field

from app.agent.llm_client import SYSTEM_PROMPT, build_user_prompt, get_llm_model
from app.agent.context_window import build_llm_context_window, estimate_messages_chars
from app.agent.response_builder import (
    build_citations,
    build_fallback_answer,
    build_steps,
    should_suggest_ticket,
)
from app.agent.state import AgentState, ConversationTurn
from app.agent.tool_executor import execute_tool_calls, list_tools
from app.config import config
from app.observability import record_llm_fallback
from app.rag.retrieval import retrieve_knowledge

logger = logging.getLogger(__name__)

MAX_TOOL_ROUNDS = 1


class RetrievalDecision(BaseModel):
    """知识库检索路由的结构化判断结果。"""

    should_retrieve: bool = Field(description="是否需要检索企业内部知识库")
    should_reuse_recent_context: bool = Field(
        default=False,
        description="是否可以直接复用同一会话最近一次检索到的知识片段",
    )
    reason: str = Field(description="简短说明判断原因")


class QueryRewriteResult(BaseModel):
    """多轮追问改写结果。"""

    query: str = Field(description="可以独立用于知识库检索的完整问题")
    reason: str = Field(description="简短说明是否以及如何进行了改写")


def reset_turn_node(_: AgentState) -> dict:
    """清理仅属于单轮请求的状态，同时保留 messages 作为会话记忆。"""
    return {
        "should_retrieve": False,
        "retrieval_route": "",
        "retrieval_reason": "",
        "retrieval_query": "",
        "knowledge_context": [],
        "citations": [],
        "answer": "",
        "ticket_suggested": False,
        "steps": [],
        "tool_rounds": 0,
        "retrieval_error": None,
        "error": None,
    }


def decide_retrieval_node(state: AgentState) -> dict:
    """判断当前问题是否需要检索企业内部知识库。"""
    request = state["request"]
    normalized_message = request.message.strip()
    if not normalized_message:
        raise ValueError("用户问题不能为空")

    try:
        recent_knowledge_context = (
            state.get("recent_knowledge_context", [])
            if config.rag_context_reuse_enabled
            else []
        )
        router_llm = get_llm_model().with_structured_output(RetrievalDecision)
        decision = router_llm.invoke([
            {
                "role": "system",
                "content": """你负责判断用户问题是否需要检索企业内部知识库。

需要检索：
- 企业内部制度、流程、操作手册、业务规则。
- 产品使用方式、故障排查、内部知识问答。
- 需要根据企业文档才能准确回答的问题。

不需要检索：
- 问候、闲聊。
- 通用知识问题。
- 时间、天气等应通过专用工具获取的实时问题。
- 与企业内部知识无关的问题。

最近知识片段复用：
- 如果最近知识片段已经足够回答当前问题，should_reuse_recent_context=true 且 should_retrieve=false。
- 如果最近知识片段没有提供当前问题所需事实，should_reuse_recent_context=false。
- 如果没有最近知识片段，不要复用。

只判断是否需要检索或复用，不要回答用户问题。""",
            },
            {
                "role": "user",
                "content": _build_retrieval_decision_prompt(
                    state.get("conversation_history", []),
                    normalized_message,
                    recent_knowledge_context,
                ),
            },
        ])
        can_reuse_recent_context = (
            config.rag_context_reuse_enabled
            and decision.should_reuse_recent_context
            and bool(recent_knowledge_context)
        )
        if can_reuse_recent_context:
            logger.info(
                "LangGraph 最近知识复用路由完成，reason=%s",
                decision.reason,
            )
            return {
                "should_retrieve": False,
                "retrieval_route": "reuse_recent",
                "retrieval_reason": decision.reason,
                "knowledge_context": recent_knowledge_context,
            }

        should_retrieve = decision.should_retrieve
        if decision.should_reuse_recent_context and not can_reuse_recent_context:
            should_retrieve = True

        logger.info(
            "LangGraph 知识库检索路由完成，should_retrieve=%s，should_reuse_recent_context=%s，reason=%s",
            should_retrieve,
            decision.should_reuse_recent_context,
            decision.reason,
        )
        return {
            "should_retrieve": should_retrieve,
            "retrieval_route": "search" if should_retrieve else "skip",
            "retrieval_reason": decision.reason,
        }
    except Exception as error:
        logger.exception(
            "LangGraph 知识库检索路由失败，降级为执行检索，异常类型=%s",
            type(error).__name__,
        )
        return {
            "should_retrieve": True,
            "retrieval_route": "search",
            "retrieval_reason": f"检索路由异常：{type(error).__name__}",
        }


def rewrite_retrieval_query_node(state: AgentState) -> dict:
    """将多轮追问改写为可独立用于知识检索的问题。"""
    normalized_message = state["request"].message.strip()
    if not normalized_message:
        raise ValueError("用户问题不能为空")

    conversation_history = state.get("conversation_history", [])
    if not config.rag_query_rewrite_enabled or not conversation_history:
        return {
            "retrieval_query": normalized_message,
        }

    try:
        rewrite_llm = get_llm_model().with_structured_output(QueryRewriteResult)
        result = rewrite_llm.invoke([
            {
                "role": "system",
                "content": """你负责将多轮对话中的当前用户问题改写为可以独立用于企业知识库检索的完整问题。

规则：
- 只补充历史中已经明确出现的上下文。
- 处理指代、省略和口语化追问。
- 不要回答问题。
- 不要添加历史中不存在的信息。
- 如果当前问题已经完整，原样返回。""",
            },
            {
                "role": "user",
                "content": _build_history_aware_prompt(
                    conversation_history,
                    normalized_message,
                ),
            },
        ])
        rewritten_query = result.query.strip()
        if not rewritten_query:
            raise ValueError("query rewrite 返回内容为空")

        logger.info(
            "LangGraph 检索问题改写完成，query=%s，reason=%s",
            rewritten_query,
            result.reason,
        )
        return {
            "retrieval_query": rewritten_query,
        }
    except Exception as error:
        logger.exception(
            "LangGraph 检索问题改写失败，降级为原始问题，异常类型=%s",
            type(error).__name__,
        )
        return {
            "retrieval_query": normalized_message,
        }


def retrieve_knowledge_node(state: AgentState) -> dict:
    """执行知识库检索，并在命中时更新当前和最近知识片段。"""
    request = state["request"]
    retrieval_query = state.get("retrieval_query", "").strip() or request.message.strip()

    try:
        logger.info("LangGraph 节点自动检索知识上下文，query=%s", retrieval_query)
        knowledge_context = retrieve_knowledge(retrieval_query, config.rag_top_k)
        result = {
            "knowledge_context": knowledge_context,
        }
        if knowledge_context:
            result["recent_knowledge_context"] = knowledge_context
        return {
            **result,
        }
    except Exception as error:
        logger.exception(
            "LangGraph 知识库检索失败，本次对话不携带知识上下文，异常类型=%s",
            type(error).__name__,
        )
        return {
            "knowledge_context": [],
            "retrieval_error": type(error).__name__,
        }


def prepare_prompt_node(state: AgentState) -> dict:
    """为当前轮次追加 prompt，并在会话首轮加入 system prompt。"""
    normalized_message = state["request"].message.strip()
    if not normalized_message:
        raise ValueError("用户问题不能为空")

    messages = []
    if not state.get("messages"):
        messages.append({"role": "system", "content": SYSTEM_PROMPT})
    messages.append({
        "role": "user",
        "content": build_user_prompt(
            normalized_message,
            state.get("knowledge_context", []),
        ),
    })
    # 配置checkpointer后，每轮会话时，graph会自动加载最新的状态从存储中恢复到state中，因此我们不需要在state里显式传递conversation_history，messages等状态，graph会自动帮我们管理这些状态的持久化和恢复，我们只需要在节点函数里关注当前节点的输入输出即可，局部更新需要更新的状态字段即可，graph会帮我们合并到全局状态里去
    # logger.info("当前agent state messages=%s", state.get("messages"))
    return {"messages": messages}

def call_llm_node(state: AgentState) -> dict:
    """调用 LLM 节点"""
    messages = state.get("messages", [])

    # logger.info("call_llm_node 输入消息=%s", messages)
    if not messages:
        raise ValueError("LLM 消息不能为空")

    llm_messages = build_llm_context_window(
        messages,
        max_messages=config.AGENT_CONTEXT_MAX_MESSAGES,
        recent_messages=config.AGENT_CONTEXT_RECENT_MESSAGES,
        max_chars=config.AGENT_CONTEXT_MAX_CHARS,
    ) # 构建 LLM 上下文窗口（本次调用要传给llm的消息，不会把全部消息都传给llm）
    logger.info(
        "LangGraph LLM 上下文窗口构建完成，rawMessagesCount=%s，llmMessagesCount=%s，rawChars=%s，llmChars=%s，trimmed=%s，llm_messages=%s",
        len(messages),
        len(llm_messages),
        estimate_messages_chars(messages),
        estimate_messages_chars(llm_messages),
        len(llm_messages) != len(messages),
        llm_messages,
    )

    
    try:
        llm_with_tools = get_llm_model().bind_tools(list_tools())
        response = llm_with_tools.invoke(llm_messages)  #返回当前llm回复的结果，state中messages是我们自定义更新的，如下
        # logger.info("call_llm_node 调用成功，消息=%s", response)
        return {"messages": [response], "error": None}
    except Exception as error:
        logger.exception("LangGraph LLM 调用失败，异常类型=%s", type(error).__name__)
        return {"error": type(error).__name__}


def execute_tools_node(state: AgentState) -> dict:
    """执行 LLM 请求的工具调用，并将结果追加到消息列表。"""
    messages = state.get("messages", [])
    if not messages:
        raise ValueError("工具执行前消息不能为空")

    tool_calls = getattr(messages[-1], "tool_calls", [])
    if not tool_calls:
        return {"messages": []}

    tool_rounds = state.get("tool_rounds", 0)
    if tool_rounds >= MAX_TOOL_ROUNDS:
        return {"error": "工具调用轮次超过限制"}

    logger.info("LangGraph 节点执行工具调用，数量=%s", len(tool_calls))
    try:
        return {
            "messages": execute_tool_calls(tool_calls),
            "tool_rounds": tool_rounds + 1,
            "error": None,
        }
    except Exception as error:
        logger.exception("LangGraph 工具调用失败，异常类型=%s", type(error).__name__)
        return {"error": type(error).__name__}


def build_response_node(state: AgentState) -> dict:
    """构建响应节点"""
    answer = _get_last_answer(state)
    request = state["request"]
    knowledge_context = state.get("knowledge_context", [])
    ticket_suggested = should_suggest_ticket(request.message)
    return {
        "answer": answer,
        "citations": build_citations(knowledge_context),
        "ticket_suggested": ticket_suggested,
        "steps": build_steps(
            ticket_suggested,
            retrieval_route=state.get("retrieval_route", ""),
            retrieval_reason=state.get("retrieval_reason", ""),
            retrieval_query=state.get("retrieval_query", ""),
            retrieval_error=state.get("retrieval_error"),
        ),
    }


def fallback_node(state: AgentState) -> dict:
    """LLM 或工具调用失败时返回可用的降级响应。"""
    record_llm_fallback()
    request = state["request"]
    knowledge_context = state.get("knowledge_context", [])
    ticket_suggested = should_suggest_ticket(request.message)
    return {
        "answer": build_fallback_answer(knowledge_context),
        "citations": build_citations(knowledge_context),
        "ticket_suggested": ticket_suggested,
        "steps": build_steps(
            ticket_suggested,
            retrieval_route=state.get("retrieval_route", ""),
            retrieval_reason=state.get("retrieval_reason", ""),
            retrieval_query=state.get("retrieval_query", ""),
            retrieval_error=state.get("retrieval_error"),
        ),
    }


def record_conversation_node(state: AgentState) -> dict:
    """记录当前轮次的精简问答历史，供后续检索路由和 query rewrite 使用。"""
    request = state["request"]
    normalized_message = request.message.strip()
    answer = state.get("answer", "").strip()
    if not normalized_message or not answer:
        raise ValueError("无法记录空的对话历史")

    return {
        "conversation_history": [{
            "user_message": normalized_message,
            "assistant_answer": answer,
        }],
    }


def route_after_llm(state: AgentState) -> str:
    """根据 LLM 输出决定执行工具、构建响应或进入降级节点。"""
    if state.get("error"):
        return "fallback"

    messages = state.get("messages", [])
    if not messages:
        return "fallback"

    last_message = messages[-1]
    tool_calls = getattr(last_message, "tool_calls", [])
    if tool_calls:
        if state.get("tool_rounds", 0) >= MAX_TOOL_ROUNDS:
            logger.warning("LangGraph 工具调用轮次已达到上限")
            return "fallback"
        return "execute_tools"

    if _get_message_text(last_message):
        return "build_response"
    return "fallback"


def route_after_retrieval_decision(state: AgentState) -> str:
    """根据检索决策选择是否查询知识库。"""
    if state.get("should_retrieve", False):
        return "rewrite_retrieval_query"
    return "prepare_prompt"


def route_after_tools(state: AgentState) -> str:
    """工具执行成功后再次调用 LLM，失败时进入降级节点。"""
    if state.get("error"):
        return "fallback"
    return "call_llm"


def _get_last_answer(state: AgentState) -> str:
    """从消息历史中取出最后一条 LLM 回答文本。"""
    messages = state.get("messages", [])
    if not messages:
        raise ValueError("无法从空消息中构建回答")

    answer = _get_message_text(messages[-1])
    if not answer:
        raise ValueError("LLM 返回内容为空")
    return answer


def _get_message_text(message: AIMessage) -> str:
    """提取消息中的纯文本内容，非字符串内容返回空字符串。"""
    content = getattr(message, "content", "")
    if not isinstance(content, str):
        return ""
    return content.strip()


def _format_recent_knowledge_context(recent_knowledge_context: list) -> str:
    """将最近知识片段格式化为复用判断可读的文本。"""
    if not recent_knowledge_context:
        return "无"

    return "\n\n".join(
        "\n".join([
            f"[片段 {index}]",
            f"文档：{getattr(item, 'document_title', None) or '未知文档'}",
            f"文件：{getattr(item, 'file_name', None) or '未知文件'}",
            f"内容：{item.content.strip()}",
        ])
        for index, item in enumerate(recent_knowledge_context, start=1)
    )


def _build_history_aware_prompt(
    conversation_history: list[ConversationTurn],
    normalized_message: str,
) -> str:
    """构造包含精简历史和当前问题的 prompt。"""
    history_text = _format_conversation_history(conversation_history)
    return f"""最近对话历史：
{history_text}

当前用户问题：
{normalized_message}"""


def _build_retrieval_decision_prompt(
    conversation_history: list[ConversationTurn],
    normalized_message: str,
    recent_knowledge_context: list,
) -> str:
    """构造检索路由 prompt，包含历史、当前问题和最近知识片段。"""
    return f"""{_build_history_aware_prompt(conversation_history, normalized_message)}

最近知识片段：
{_format_recent_knowledge_context(recent_knowledge_context)}

请判断当前问题是否需要新的知识库检索，或者是否可以直接复用最近知识片段。"""


def _format_conversation_history(conversation_history: list[ConversationTurn]) -> str:
    """将精简对话历史格式化为路由和改写模型可读的文本。"""
    if not conversation_history:
        return "无"

    return "\n\n".join(
        "\n".join([
            f"[第 {index} 轮]",
            f"用户：{turn['user_message']}",
            f"助手：{turn['assistant_answer']}",
        ])
        for index, turn in enumerate(conversation_history, start=1)
    )
