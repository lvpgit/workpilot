from collections.abc import Sequence
from typing import Any


def estimate_message_chars(message: Any) -> int:
    """估算单条消息内容字符数，兼容 LangChain message 和 dict message。"""
    content = _get_message_content(message)
    return len(_content_to_text(content))


def estimate_messages_chars(messages: Sequence[Any]) -> int:
    """估算消息列表的总字符数。"""
    return sum(estimate_message_chars(message) for message in messages)


def build_llm_context_window(
    messages: Sequence[Any],
    max_messages: int,
    recent_messages: int,
    max_chars: int,
    *,
    current_turn_only: bool = False,
) -> list[Any]:
    """构建发送给 LLM 的受控上下文窗口。

    current_turn_only 为真时只返回必保消息，否则按条数和字符预算补充历史。
    该函数不会修改传入的原始 messages。裁剪优先保留：
    - 首条 system prompt；
    - 当前轮最近的 user message；
    - 最近若干条消息；
    - 尾部未完成的 tool exchange，避免 ToolMessage 或 tool_calls 被裁成非法结构。
    1. 先确定必保消息：
    - 第一条 system
    - 最后一条用户消息，也就是当前问题
    - 尾部工具调用链，避免 AIMessage(tool_calls) 和 ToolMessage 被裁坏

    2. 加入最近 AGENT_CONTEXT_RECENT_MESSAGES 条消息。
    3. 如果超过 AGENT_CONTEXT_MAX_MESSAGES，从最早的非必保消息开始删。
    4. 如果总字符数超过 AGENT_CONTEXT_MAX_CHARS，继续从最早的非必保消息开始删。
    5. 最后修复工具调用链：
        - 孤立的 ToolMessage 会被移除
        - 没有对应 ToolMessage 的 AIMessage(tool_calls) 会被移除
    
    6. 按原始顺序返回最终 llm_messages。
    """
    if not messages:
        return []

    normalized_max_messages = max(1, max_messages)
    normalized_recent_messages = max(1, min(recent_messages, len(messages)))
    normalized_max_chars = max(1, max_chars)

    required_indices = _required_message_indices(messages)
    selected_indices = required_indices.copy()
    # 独立操作不重放旧问答，但必须保留本轮的工具调用和结果。
    if not current_turn_only:
        selected_indices.update(range(max(0, len(messages) - normalized_recent_messages), len(messages)))

    selected_indices = _drop_oldest_optional_by_count(
        messages,
        selected_indices,
        required_indices=required_indices,
        max_messages=normalized_max_messages,
    )
    selected_indices = _drop_oldest_optional_by_chars(
        messages,
        selected_indices,
        required_indices=required_indices,
        max_chars=normalized_max_chars,
    )
    selected_indices = _repair_tool_exchange(messages, selected_indices)

    return [messages[index] for index in sorted(selected_indices)]


def _required_message_indices(messages: Sequence[Any]) -> set[int]:
    """返回裁剪过程中必须保留的消息索引集合。"""
    required_indices: set[int] = set()

    system_index = _first_system_index(messages)
    if system_index is not None:
        required_indices.add(system_index)  # 保留首条 system 消息

    last_user_index = _last_user_index(messages)
    if last_user_index is not None:
        required_indices.add(last_user_index) # 保留当前轮最近的 user 消息

    required_indices.update(_tail_tool_exchange_indices(messages)) # 保留尾部未完成的 tool exchange
    return required_indices


def _drop_oldest_optional_by_count(
    messages: Sequence[Any],
    selected_indices: set[int],
    required_indices: set[int],
    max_messages: int,
) -> set[int]:
    """按消息数量上限移除最早的非必保消息。"""
    trimmed_indices = set(selected_indices)
    while len(trimmed_indices) > max_messages:
        removable_index = _oldest_optional_index(trimmed_indices, required_indices)
        if removable_index is None:
            break
        trimmed_indices.remove(removable_index)
    return trimmed_indices


def _drop_oldest_optional_by_chars(
    messages: Sequence[Any],
    selected_indices: set[int],
    required_indices: set[int],
    max_chars: int,
) -> set[int]:
    """按字符数上限移除最早的非必保消息。"""
    trimmed_indices = set(selected_indices)
    while _selected_chars(messages, trimmed_indices) > max_chars:
        removable_index = _oldest_optional_index(trimmed_indices, required_indices)
        if removable_index is None:
            break
        trimmed_indices.remove(removable_index)
    return trimmed_indices


def _oldest_optional_index(
    selected_indices: set[int],
    required_indices: set[int],
) -> int | None:
    """找到当前已选索引中最早且允许被裁剪的索引。"""
    optional_indices = sorted(selected_indices - required_indices)
    if not optional_indices:
        return None
    return optional_indices[0]


def _selected_chars(messages: Sequence[Any], selected_indices: set[int]) -> int:
    """计算已选消息索引对应的总字符数。"""
    return estimate_messages_chars([
        messages[index]
        for index in sorted(selected_indices)
    ])


def _first_system_index(messages: Sequence[Any]) -> int | None:
    """返回第一条 system 消息的索引；不存在时返回 None。"""
    for index, message in enumerate(messages):
        if _message_role(message) == "system":
            return index
    return None


def _last_user_index(messages: Sequence[Any]) -> int | None:
    """返回最后一条用户消息的索引；不存在时返回 None。"""
    for index in range(len(messages) - 1, -1, -1):
        if _message_role(messages[index]) in {"human", "user"}:
            return index
    return None


def _tail_tool_exchange_indices(messages: Sequence[Any]) -> set[int]:
    """返回尾部工具调用链相关索引，避免裁剪出非法 tool exchange。"""
    if not messages or _message_role(messages[-1]) != "tool":
        return set()

    tool_start = len(messages) - 1
    while tool_start > 0 and _message_role(messages[tool_start - 1]) == "tool":
        tool_start -= 1

    tool_call_index = tool_start - 1
    if tool_call_index < 0 or not _has_tool_calls(messages[tool_call_index]):
        return set(range(tool_start, len(messages)))

    return set(range(tool_call_index, len(messages)))


def _repair_tool_exchange(
    messages: Sequence[Any],
    selected_indices: set[int],
) -> set[int]:
    """移除被裁剪后变成孤立状态的 tool call 或 tool result 消息。"""
    repaired_indices = set(selected_indices)
    changed = True

    while changed:
        changed = False
        sorted_indices = sorted(repaired_indices)

        for index in sorted_indices:
            if _message_role(messages[index]) == "tool" and not _has_selected_tool_call_before(
                messages,
                sorted_indices,
                index,
            ):
                repaired_indices.remove(index)
                changed = True
                break

            if _has_tool_calls(messages[index]) and not _has_selected_tool_after(
                messages,
                sorted_indices,
                index,
            ):
                repaired_indices.remove(index)
                changed = True
                break

    return repaired_indices


def _has_selected_tool_call_before(
    messages: Sequence[Any],
    sorted_indices: list[int],
    tool_index: int,
) -> bool:
    """判断某条已选 ToolMessage 前方是否仍保留对应的 tool call 消息。"""
    previous_indices = [index for index in sorted_indices if index < tool_index]
    for previous_index in reversed(previous_indices):
        role = _message_role(messages[previous_index])
        if role == "tool":
            continue
        return _has_tool_calls(messages[previous_index])
    return False


def _has_selected_tool_after(
    messages: Sequence[Any],
    sorted_indices: list[int],
    tool_call_index: int,
) -> bool:
    """判断某条带 tool_calls 的消息后方是否仍保留工具结果消息。"""
    next_indices = [index for index in sorted_indices if index > tool_call_index]
    if not next_indices:
        return False
    return _message_role(messages[next_indices[0]]) == "tool"


def _message_role(message: Any) -> str:
    """读取消息角色，兼容 dict message 和 LangChain message 对象。"""
    if isinstance(message, dict):
        return str(message.get("role", "")).lower()
    return str(getattr(message, "type", getattr(message, "role", ""))).lower()


def _has_tool_calls(message: Any) -> bool:
    """判断消息是否包含模型请求的工具调用。"""
    if isinstance(message, dict):
        return bool(message.get("tool_calls"))
    return bool(getattr(message, "tool_calls", []))


def _get_message_content(message: Any) -> Any:
    """读取消息内容，兼容 dict message 和 LangChain message 对象。"""
    if isinstance(message, dict):
        return message.get("content", "")
    return getattr(message, "content", "")


def _content_to_text(content: Any) -> str:
    """将字符串、多模态列表或字典内容转换为可计数字符串。"""
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(_content_to_text(item) for item in content)
    if isinstance(content, dict):
        return "".join(_content_to_text(value) for value in content.values())
    return str(content)
