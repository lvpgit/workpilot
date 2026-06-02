import logging

from langchain_core.messages import AIMessage
from pydantic import BaseModel, Field

from app.agent.llm_client import SYSTEM_PROMPT, build_user_prompt, get_llm_model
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
    reason: str = Field(description="简短说明判断原因")


class QueryRewriteResult(BaseModel):
    """多轮追问改写结果。"""

    query: str = Field(description="可以独立用于知识库检索的完整问题")
    reason: str = Field(description="简短说明是否以及如何进行了改写")


def reset_turn_node(_: AgentState) -> dict:
    """清理仅属于单轮请求的状态，同时保留 messages 作为会话记忆。"""
    return {
        "should_retrieve": False,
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

    if request.knowledge_context:
        return {
            "should_retrieve": False,
            "retrieval_reason": "请求已携带知识上下文，无需再次检索",
            "knowledge_context": request.knowledge_context,
        }

    try:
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

只判断是否需要检索，不要回答用户问题。""",
            },
            {
                "role": "user",
                "content": _build_history_aware_prompt(
                    state.get("conversation_history", []),
                    normalized_message,
                ),
            },
        ])
        logger.info(
            "LangGraph 知识库检索路由完成，should_retrieve=%s，reason=%s",
            decision.should_retrieve,
            decision.reason,
        )
        return {
            "should_retrieve": decision.should_retrieve,
            "retrieval_reason": decision.reason,
        }
    except Exception as error:
        logger.exception(
            "LangGraph 知识库检索路由失败，降级为执行检索，异常类型=%s",
            type(error).__name__,
        )
        return {
            "should_retrieve": True,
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
    """知识检索节点"""
    request = state["request"]
    if request.knowledge_context:  # 后端携带优先使用后端的知识上下文
        return {"knowledge_context": request.knowledge_context}  # 局部更新

    retrieval_query = state.get("retrieval_query", "").strip() or request.message.strip()
    try:
        logger.info("LangGraph 节点自动检索知识上下文，query=%s", retrieval_query)
        return {
            "knowledge_context": retrieve_knowledge(retrieval_query, config.rag_top_k)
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
    logger.info("当前agent state messages=%s", state.get("messages"))
    return {"messages": messages}


def call_llm_node(state: AgentState) -> dict:
    """调用 LLM 节点"""
    messages = state.get("messages", [])
    if not messages:
        raise ValueError("LLM 消息不能为空")

    try:
        llm_with_tools = get_llm_model().bind_tools(list_tools())
        response = llm_with_tools.invoke(messages)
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
        "steps": build_steps(ticket_suggested),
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
        "steps": build_steps(ticket_suggested),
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
    messages = state.get("messages", [])
    if not messages:
        raise ValueError("无法从空消息中构建回答")

    answer = _get_message_text(messages[-1])
    if not answer:
        raise ValueError("LLM 返回内容为空")
    return answer


def _get_message_text(message: AIMessage) -> str:
    content = getattr(message, "content", "")
    if not isinstance(content, str):
        return ""
    return content.strip()


def _build_history_aware_prompt(
    conversation_history: list[ConversationTurn],
    normalized_message: str,
) -> str:
    history_text = _format_conversation_history(conversation_history)
    return f"""最近对话历史：
{history_text}

当前用户问题：
{normalized_message}"""


def _format_conversation_history(conversation_history: list[ConversationTurn]) -> str:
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
