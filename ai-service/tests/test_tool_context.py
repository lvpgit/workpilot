"""验证工具委托只属于当前图执行，不进入模型参数和检查点。"""

from unittest import TestCase
from unittest.mock import MagicMock, patch

from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import START, StateGraph
from langgraph.types import Command, interrupt

from app.agent.tool_context import GRANT_HEADER, ToolContext
from app.tools.search_tickets import search_tickets


class ToolContextTest(TestCase):
    """用真实 LangGraph 中断和工具调用验证请求隔离，不请求模型和业务后端。"""

    def test_grant_is_replaced_on_resume_and_excluded_from_checkpoints(self):
        """恢复时同一节点重跑，工具必须获得新凭据，旧凭据不进入会话。"""
        def search_then_wait(state: dict) -> dict:
            """按输入状态查询工单并暂停，返回人工决策。"""
            search_tickets.invoke({"keyword": state["query"]})
            return {"decision": interrupt("确认")}

        saver = InMemorySaver()
        builder = StateGraph(dict, context_schema=ToolContext)
        builder.add_node("query_tickets", search_then_wait)
        builder.add_edge(START, "query_tickets")
        graph = builder.compile(checkpointer=saver)
        config = {"configurable": {"thread_id": "grant-test"}}
        response = MagicMock()
        response.__enter__.return_value.read.return_value = b'{"success":true,"data":[]}'
        with patch("app.tools.search_tickets.urlopen", return_value=response) as send:
            list(graph.stream({"query": "支付"}, config, context=ToolContext("first-grant")))
            graph.invoke(Command(resume="approve"), config, context=ToolContext("second-grant"))
            headers = [call.args[0].get_header(GRANT_HEADER.capitalize()) for call in send.call_args_list]
            self.assertEqual(headers, ["first-grant", "second-grant"])

        self.assertNotIn("grant", search_tickets.args)
        for value in ("first-grant", "second-grant"):
            self.assertNotIn(value, repr(list(saver.list(config))))
            self.assertNotIn(value, repr(ToolContext(value)))
