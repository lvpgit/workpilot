# LangChain Messages 与 Agent 返回结构

## 1. 文档目的

本文用于解释 WorkPilot 当前最容易混淆的几个概念：

- LangChain 官方 `messages` 是什么结构。
- `SystemMessage`、`HumanMessage`、`AIMessage`、`ToolMessage` 分别表示什么。
- 普通 chat model、手写 LangGraph `StateGraph`、LangChain `create_agent` 的 `invoke(...)` 返回值有什么区别。
- LangGraph 手写 Agent 和 `create_agent` 创建的 Agent，`messages` 是否相同。

当前本地环境版本：

```text
langchain==1.2.13
langchain-core==1.2.23
langgraph==1.1.3
```

官方参考：

```text
https://docs.langchain.com/oss/python/langchain/messages
https://docs.langchain.com/oss/python/langchain/agents
https://docs.langchain.com/oss/python/langgraph/use-graph-api
```

## 2. 一句话结论

LangChain 的 `messages` 是一组带角色、内容和元数据的消息对象，用来表示模型输入和模型输出。

Chat model 的 `invoke(...)` 通常返回一条 `AIMessage`。

LangGraph graph 或 `create_agent` 的 `invoke(...)` 通常返回一个 `dict` state；其中 `state["messages"]` 里最后一条消息才是最终模型回复。

所以要先分清楚你调用的是：

```text
model.invoke(...)         -> AIMessage
graph.invoke(...)         -> dict state
create_agent(...).invoke  -> dict state
```
messages通常是一个list，装整个agent执行过程中的各种中间消息，里面包含 `BaseMessage` 的子类，例如SystemMessage、HumanMessage、AIMessage、ToolMessage等。这些消息对象用于表示模型的输入和输出，帮助模型理解上下文并生成适当的回复。
## 3. LangChain messages 的基本结构

LangChain message 是 `BaseMessage` 的子类。常见类型：

| 类型 | 常见 role/type | 含义 |
|---|---|---|
| `SystemMessage` | `system` | 系统指令，告诉模型如何行动 |
| `HumanMessage` | `human` / `user` | 用户输入 |
| `AIMessage` | `ai` / `assistant` | 模型输出 |
| `ToolMessage` | `tool` | 工具执行结果，回传给模型 |

所有 message 大体都包含：

| 字段 | 含义 |
|---|---|
| `content` | 发送给模型或模型返回的主要内容，可以是字符串，也可以是多模态 content block 列表 |
| `id` | 消息 ID，可能由 LangChain 生成，也可能来自模型供应商 |
| `name` | 可选名称，部分 provider 会用，部分会忽略 |
| `additional_kwargs` | provider 原始扩展字段 |
| `response_metadata` | provider 响应元数据，例如模型名、finish reason |

`AIMessage` 还常见：

| 字段 | 含义 |
|---|---|
| `tool_calls` | 模型请求调用的工具列表 |
| `invalid_tool_calls` | 解析失败或非法的工具调用 |
| `usage_metadata` | token 用量，provider 支持时才有 |

`ToolMessage` 还常见：

| 字段 | 含义 |
|---|---|
| `tool_call_id` | 对应哪一个 `AIMessage.tool_calls[i]["id"]` |
| `artifact` | 可选，不发给模型的程序侧附加数据 |

## 4. message 可以用对象，也可以用 dict

LangChain 支持官方 message 对象：

```python
from langchain_core.messages import SystemMessage, HumanMessage, AIMessage

messages = [
    SystemMessage("你是企业内部知识库助手。"),
    HumanMessage("临时权限怎么申请？"),
    AIMessage("请在权限平台提交申请。"),
    HumanMessage("最长可以申请几天？"),
]
```

也支持 OpenAI 风格的 dict：

```python
messages = [
    {"role": "system", "content": "你是企业内部知识库助手。"},
    {"role": "user", "content": "临时权限怎么申请？"},
    {"role": "assistant", "content": "请在权限平台提交申请。"},
    {"role": "user", "content": "最长可以申请几天？"},
]
```

在 LangGraph 里，如果 `messages` 字段使用 `add_messages` reducer，dict message 会被转换和合并到标准 message 列表中。

WorkPilot 当前就是这种方式：

```python
messages: Annotated[list[AnyMessage], add_messages]
```
messages里一般存的是全部的聊天记录，但在调用模型回复时，可以自定义将messages里最近的几条或者符合条件的消息传给模型，通过修剪、截取来控制上下文长度和相关性。
## 5. chat model.invoke(...) 返回什么

直接调用模型：

```python
response = model.invoke([
    {"role": "user", "content": "你好"}
])
```

返回值通常是：

```python
AIMessage(...)
```

示意结构：

```python
AIMessage(
    content="你好，我可以帮你什么？",
    additional_kwargs={},
    response_metadata={...},
    id="...",
    tool_calls=[],
    invalid_tool_calls=[],
    usage_metadata={...},
)
```

如果模型决定调用工具，`content` 可能为空或很短，关键内容在 `tool_calls`：

```python
AIMessage(
    content="",
    tool_calls=[{
        "name": "get_current_time",
        "args": {"timezone": "Asia/Shanghai"},
        "id": "call-1",
        "type": "tool_call",
    }],
)
```

这也是 WorkPilot 当前 `call_llm_node` 里判断是否进入 `execute_tools_node` 的依据。

## 6. 工具调用时 messages 的合法顺序

工具调用不是直接把工具结果当最终回答。合法顺序通常是：

```text
HumanMessage
-> AIMessage(tool_calls=[...])
-> ToolMessage(tool_call_id=...)
-> AIMessage(content="最终回答")
```

示例：

```python
from langchain_core.messages import HumanMessage, AIMessage, ToolMessage

messages = [
    HumanMessage("现在北京几点？"),
    AIMessage(
        content="",
        tool_calls=[{
            "name": "get_current_time",
            "args": {"timezone": "Asia/Shanghai"},
            "id": "call-1",
            "type": "tool_call",
        }],
    ),
    ToolMessage(
        content='"2026-06-03T14:00:00+08:00"',
        tool_call_id="call-1",
        name="get_current_time",
    ),
]

response = model.invoke(messages)
```

注意：

- `ToolMessage.tool_call_id` 必须能对应前面某个 `AIMessage.tool_calls[i]["id"]`。
- 不能留下孤立的 `ToolMessage`。
- 也不能留下带 `tool_calls` 的 `AIMessage`，却把后面的 `ToolMessage` 裁掉。

这就是长对话上下文裁剪时必须保护尾部 tool exchange 的原因。

## 7. LangGraph StateGraph.invoke(...) 返回什么

LangGraph 的 `StateGraph` 是围绕 state 执行的。节点返回局部更新，graph 合并成最终 state。

示意：

```python
result = graph.invoke({
    "messages": [{"role": "user", "content": "你好"}]
})
```

返回值通常是完整 state：

```python
{
    "messages": [
        HumanMessage(content="你好"),
        AIMessage(content="你好，我可以帮你什么？"),
    ],
    "extra_field": ...
}
```

如果 state 里还有其他字段，也会一起返回。是否返回某个字段，取决于：

- 这个字段是否在 state schema 中。
- 输入是否传入该字段。
- 节点是否写入该字段。
- graph 是否配置了单独的 output schema。

WorkPilot 当前调用：

```python
response = agent.invoke(
    {"request": request},
    config={"configurable": {"thread_id": request.conversation_id}},
)
```

返回的是最终 `AgentState`，不是单条 `AIMessage`。

WorkPilot 随后手动取字段组装接口响应：

```python
return AgentChatResponse(
    conversation_id=request.conversation_id,
    answer=response["answer"],
    steps=response["steps"],
    citations=response["citations"],
    ticket_suggested=response["ticket_suggested"],
)
```

## 8. create_agent 创建的 Agent 是什么

LangChain 官方 `create_agent(...)` 是更高层封装。它会创建一个基于 LangGraph 的 agent runtime。

本地离线验证：

```python
from langchain.agents import create_agent
from langchain_core.language_models.fake_chat_models import FakeListChatModel

model = FakeListChatModel(responses=["hello"])
agent = create_agent(model=model, tools=[])

print(type(agent))
```

输出：

```text
<class 'langgraph.graph.state.CompiledStateGraph'>
```

也就是说，`create_agent(...)` 返回的也是可执行 graph，只是 graph 结构由 LangChain 帮你搭好。

## 9. create_agent.invoke(...) 返回什么

官方推荐调用方式：

```python
result = agent.invoke({
    "messages": [{"role": "user", "content": "What's the weather?"}]
})
```

本地离线验证的返回结构：

```python
{
    "messages": [
        HumanMessage(content="hi"),
        AIMessage(content="hello"),
    ]
}
```

返回类型是：

```text
dict
```

默认至少有：

```python
result["messages"]
```

如果使用结构化输出，LangChain 还可能在 state 中增加：

```python
result["structured_response"]
```

如果使用 middleware、context schema 或其他扩展，state 结构也可能继续变化。

## 10. 手写 LangGraph Agent 和 create_agent 的 messages 是否相同

答案：**message 对象类型基本相同，state 结构不一定相同。**

相同点：

- 都使用 LangChain message 类型，例如 `HumanMessage`、`AIMessage`、`ToolMessage`。
- 都可以接受 dict message，例如 `{"role": "user", "content": "..."}`。
- 工具调用时都遵循 `AIMessage.tool_calls -> ToolMessage -> AIMessage` 这套消息协议。

不同点：

| 对比项 | WorkPilot 手写 LangGraph | LangChain `create_agent` |
|---|---|---|
| graph 结构 | 自己定义节点和边 | LangChain 自动生成 |
| state 字段 | 自定义 `AgentState`，包含 `request`、`knowledge_context`、`answer` 等 | 默认围绕 `messages`，可通过配置扩展 |
| RAG 流程 | 自己拆成路由、rewrite、检索、rerank、prompt 节点 | 需要通过工具、middleware 或自定义图扩展 |
| 返回值 | 完整 `AgentState` | 完整 agent state，默认含 `messages` |
| 最终回答位置 | `response["answer"]` | 通常是 `result["messages"][-1].content` |

所以不要说两者的 “messages 完全相同” 或 “返回值完全相同”。更准确的说法是：

```text
它们共享 LangChain message 协议，但 graph state schema 由各自的 Agent 设计决定。
```
自定义图结构的agent，对messages的各种操作可以在各node里进行操作，create_agent生成的agent，messages的操作则需要通过工具调用或者middleware来实现。
## 11. invoke 返回结构和输入有关系吗

有关系，但不是简单的 “输入什么就返回什么”。

### 11.1 调用 chat model

输入：

```python
model.invoke("你好")
model.invoke([HumanMessage("你好")])
model.invoke([{"role": "user", "content": "你好"}])
```

通常都返回：

```python
AIMessage
```

输入格式会影响模型看到的上下文，但返回类型仍然通常是 `AIMessage`。

### 11.2 调用 LangGraph graph

输入：

```python
graph.invoke({"messages": [...]})
```

返回：

```python
dict state
```

返回 state 的字段取决于：

- graph 的 state schema。
- 输入 state。
- 节点实际写入了哪些字段。
- reducer 如何合并字段。
- checkpointer 是否按 `thread_id` 恢复了历史状态。
- 是否配置 output schema。

### 11.3 调用 create_agent

输入：

```python
agent.invoke({"messages": [...]})
```

返回：

```python
dict state
```

默认重点看：

```python
result["messages"][-1]
```

如果调用过程中发生工具调用，中间消息也会留在 `messages` 里：

```text
HumanMessage
AIMessage(tool_calls=[...])
ToolMessage(...)
AIMessage(content="最终回答")
```

## 12. WorkPilot 当前代码怎么读

当前状态定义：

```python
class AgentState(TypedDict, total=False):
    request: Required[AgentChatRequest]
    conversation_history: Annotated[list[ConversationTurn], add_conversation_turns]
    messages: Annotated[list[AnyMessage], add_messages]
    answer: str
    citations: list[str]
    steps: list[str]
```

`prepare_prompt_node` 做的是追加本轮 prompt：

```python
return {"messages": messages}
```

因为 `messages` 使用 `add_messages`，这里返回的是增量，不是完整历史。

`call_llm_node` 做的是调用模型：

```python
response = llm_with_tools.invoke(messages)
return {"messages": [response], "error": None}
```

这里的 `response` 是 `AIMessage`。

但是 `agent.invoke(...)` 的返回不是这个 `AIMessage`，而是 graph 执行完后的完整 `AgentState`。

最终接口返回给前端的是：

```python
AgentChatResponse(
    answer=response["answer"],
    citations=response["citations"],
    steps=response["steps"],
)
```

## 13. 最容易混淆的三层

### 第一层：message

```text
一条聊天消息
```

例如：

```python
HumanMessage(content="你好")
AIMessage(content="你好，我可以帮你什么？")
```

### 第二层：messages

```text
一组 message，表示一段上下文
```

例如：

```python
[
    SystemMessage(...),
    HumanMessage(...),
    AIMessage(...),
    HumanMessage(...),
]
```

### 第三层：state

```text
LangGraph 执行过程的共享状态
```

例如 WorkPilot：

```python
{
    "request": ...,
    "messages": [...],
    "knowledge_context": [...],
    "retrieval_query": "...",
    "answer": "...",
    "citations": [...],
}
```

所以：

```text
messages 是 state 的一个字段。
AIMessage 是 messages 列表里的一项。
graph.invoke(...) 返回的是 state，不是 messages，也不是 AIMessage。
```

## 14. 设计上的启发

对于 WorkPilot 做长对话上下文治理，要分清三件事：

1. checkpoint 里保存什么 state。
2. state["messages"] 是否继续保留完整或治理后的历史。
3. 每次真正传给 `model.invoke(...)` 的 `llm_messages` 是什么。

当前已经分两层治理：

```text
第一层：build_llm_context_window(...) 控制每次真正传给 LLM 的 llm_messages
第二层：summarize_messages_node 将较早 messages 写入 conversation_summary，并用 RemoveMessage 删除最新 State 中的旧消息
```

第一层降低模型输入成本和噪声，不改变 checkpoint 中的 `messages`。
第二层降低最新 checkpoint 的继续增长速度，但不会回头修改已经保存过的旧 checkpoint。
后续验证重点是 Redis checkpointer 下的真实长对话、跨重启恢复和前端多轮联调。
