from unittest import TestCase

from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage

from app.agent.context_window import (
    build_llm_context_window,
    estimate_message_chars,
    estimate_messages_chars,
)


class ContextWindowTest(TestCase):
    def test_estimate_message_chars_supports_langchain_and_dict_messages(self):
        self.assertEqual(2, estimate_message_chars(HumanMessage(content="问题")))
        self.assertEqual(2, estimate_message_chars({"role": "user", "content": "问题"}))
        self.assertEqual(
            4,
            estimate_message_chars({
                "role": "user",
                "content": [{"text": "问题"}, {"text": "答案"}],
            }),
        )

    def test_estimate_messages_chars_sums_messages(self):
        messages = [
            SystemMessage(content="系统"),
            HumanMessage(content="问题"),
            AIMessage(content="回答"),
        ]

        self.assertEqual(6, estimate_messages_chars(messages))

    def test_current_turn_keeps_its_tool_exchange(self):
        """独立请求排除历史与摘要，保留本轮调用和结果。无入参和返回值。"""
        messages = [
            SystemMessage(content="系统"), SystemMessage(content="摘要"),
            HumanMessage(content="旧请求"), AIMessage(content="旧回答"),
            HumanMessage(content="查询本轮工单"),
            AIMessage(content="", tool_calls=[{"name": "search_tickets", "args": {}, "id": "q"}]),
            ToolMessage(content="查询结果", tool_call_id="q"),
        ]
        window = build_llm_context_window(messages, 48, 32, 24000, current_turn_only=True)
        self.assertEqual([messages[0], *messages[4:]], window)

    def test_build_llm_context_window_keeps_system_and_current_user(self):
        messages = [
            SystemMessage(content="系统提示"),
            HumanMessage(content="旧问题"),
            AIMessage(content="旧回答"),
            HumanMessage(content="当前问题"),
        ]

        result = build_llm_context_window(
            messages,
            max_messages=3,
            recent_messages=2,
            max_chars=100,
        )

        self.assertEqual(["system", "ai", "human"], [message.type for message in result])
        self.assertEqual("系统提示", result[0].content)
        self.assertEqual("当前问题", result[-1].content)

    def test_build_llm_context_window_trims_oldest_optional_messages_by_count(self):
        messages = [
            SystemMessage(content="系统提示"),
            HumanMessage(content="问题1"),
            AIMessage(content="回答1"),
            HumanMessage(content="问题2"),
            AIMessage(content="回答2"),
            HumanMessage(content="问题3"),
        ]

        result = build_llm_context_window(
            messages,
            max_messages=4,
            recent_messages=5,
            max_chars=100,
        )

        self.assertEqual([
            "系统提示",
            "问题2",
            "回答2",
            "问题3",
        ], [message.content for message in result])

    def test_build_llm_context_window_trims_oldest_optional_messages_by_chars(self):
        messages = [
            SystemMessage(content="系统"),
            HumanMessage(content="很早的问题"),
            AIMessage(content="很早的回答"),
            HumanMessage(content="当前问题"),
        ]

        result = build_llm_context_window(
            messages,
            max_messages=10,
            recent_messages=4,
            max_chars=8,
        )

        self.assertEqual(["系统", "当前问题"], [message.content for message in result])

    def test_build_llm_context_window_keeps_required_messages_when_user_exceeds_char_limit(self):
        messages = [
            SystemMessage(content="系统"),
            HumanMessage(content="当前问题内容很长"),
        ]

        result = build_llm_context_window(
            messages,
            max_messages=1,
            recent_messages=1,
            max_chars=1,
        )

        self.assertEqual(["系统", "当前问题内容很长"], [message.content for message in result])

    def test_build_llm_context_window_does_not_mutate_original_messages(self):
        messages = [
            SystemMessage(content="系统"),
            HumanMessage(content="问题1"),
            AIMessage(content="回答1"),
            HumanMessage(content="问题2"),
        ]
        original_contents = [message.content for message in messages]

        build_llm_context_window(
            messages,
            max_messages=2,
            recent_messages=2,
            max_chars=100,
        )

        self.assertEqual(original_contents, [message.content for message in messages])

    def test_build_llm_context_window_keeps_tail_tool_exchange(self):
        tool_call_message = AIMessage(
            content="",
            tool_calls=[{
                "name": "get_current_time",
                "args": {"timezone": "Asia/Shanghai"},
                "id": "call-1",
                "type": "tool_call",
            }],
        )
        tool_message = ToolMessage(
            content='"2026-06-03T12:00:00+08:00"',
            tool_call_id="call-1",
        )
        messages = [
            SystemMessage(content="系统"),
            HumanMessage(content="旧问题"),
            AIMessage(content="旧回答"),
            HumanMessage(content="现在北京几点？"),
            tool_call_message,
            tool_message,
        ]

        result = build_llm_context_window(
            messages,
            max_messages=4,
            recent_messages=2,
            max_chars=100,
        )

        self.assertEqual("system", result[0].type)
        self.assertEqual("现在北京几点？", result[1].content)
        self.assertIs(result[2], tool_call_message)
        self.assertIs(result[3], tool_message)

    def test_build_llm_context_window_removes_orphan_tool_message(self):
        messages = [
            SystemMessage(content="系统"),
            ToolMessage(content='"ok"', tool_call_id="call-1"),
            HumanMessage(content="当前问题"),
        ]

        result = build_llm_context_window(
            messages,
            max_messages=10,
            recent_messages=3,
            max_chars=100,
        )

        self.assertEqual(["系统", "当前问题"], [message.content for message in result])
