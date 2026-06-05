# LangChain / LangGraph Streaming 学习笔记

本文整理 LangChain 和 LangGraph 官方文档中关于 streaming / event streaming 的核心内容，重点说明：

- LangChain streaming 和 LangGraph streaming 的关系。
- `stream` / `astream` 与 `stream_events` / `astream_events` 的区别。
- 常见 `stream_mode` 的含义和使用场景。
- WorkPilot 当前 `answer_delta` 流式输出的实现方式和后续演进点。

参考官方文档：

- LangChain Streaming: <https://docs.langchain.com/oss/python/langchain/streaming>
- LangChain Event Streaming: <https://docs.langchain.com/oss/python/langchain/event-streaming>
- LangGraph Streaming: <https://docs.langchain.com/oss/python/langgraph/streaming>
- LangGraph Event Streaming: <https://docs.langchain.com/oss/python/langgraph/event-streaming>

## 1. 先区分几个概念

### 1.1 普通 invoke

普通调用是一次性返回最终结果：

```python
result = agent.invoke(input, config=config)
```

特点：

- 调用方要等整个 Agent / Graph 执行结束。
- 拿到的是最终 state 或最终 response。
- 适合短任务、脚本、单元测试、无需实时 UI 的场景。

WorkPilot 当前 ai-service 的 `/agent/chat` 就是这种模式：

```python
response = agent.invoke({"request": request}, config=graph_config)
```

### 1.2 Streaming

Streaming 是边执行边产出数据：

```python
for chunk in graph.stream(input, stream_mode="messages", version="v2"):
    ...
```

或者异步：

```python
async for chunk in graph.astream(input, stream_mode="messages", version="v2"):
    ...
```

它的核心是 `stream_mode`：你告诉 LangGraph 希望收到哪类运行时事件，例如节点状态更新、LLM token、custom 事件等。

### 1.3 Event Streaming

Event Streaming 是官方更推荐的新应用模型。

典型调用：

```python
stream = graph.stream_events(input, version="v3")

for message in stream.messages:
    for delta in message.text:
        print(delta, end="", flush=True)

final_state = stream.output
```

Event Streaming 不要求你一直判断 `chunk["type"]`，而是把同一条运行事件流拆成多个“投影”：

```text
stream.messages
stream.values
stream.output
stream.subgraphs
stream.tool_calls
stream.extensions
```

可以理解为：

```text
Streaming API:
    给你原始 stream_mode chunk，你自己判断类型。

Event Streaming:
    官方帮你把原始事件整理成 typed projections，你按用途消费。
```

## 2. LangChain 和 LangGraph 的关系

LangChain agent 底层是建立在 LangGraph 之上的，所以 LangChain agent 也支持 LangGraph 的 streaming 能力。

区别在于：

```text
LangGraph
-> 更底层，面向图执行、节点状态、checkpoint、subgraph、tasks、debug。

LangChain
-> 更面向 agent 应用，围绕 create_agent、messages、tool_calls、subagents、middleware 等提供更高层的投影。
```

如果你自己用 `StateGraph` 编排节点，优先看 LangGraph streaming。

如果你用 `create_agent(...)` 创建预构建 Agent，优先看 LangChain streaming / event streaming。

WorkPilot 当前是自定义 `StateGraph(AgentState)`，因此主要看 LangGraph streaming；但因为节点内部用的是 LangChain ChatModel，所以 LLM token 仍然来自 LangChain 模型的流式能力。

## 3. 两类 API：stream_mode API 和 event streaming API

### 3.1 stream / astream

同步：

```python
for chunk in graph.stream(
    input,
    config=config,
    stream_mode=["messages", "custom"],
    version="v2",
):
    ...
```

异步：

```python
async for chunk in graph.astream(
    input,
    config=config,
    stream_mode=["messages", "custom"],
    version="v2",
):
    ...
```

返回的是一个个 chunk。使用 `version="v2"` 时，chunk 形状统一为：

```python
{
    "type": "messages" | "updates" | "custom" | "...",
    "ns": (...),
    "data": ...
}
```

常见处理方式：

```python
if chunk["type"] == "messages":
    message_chunk, metadata = chunk["data"]

if chunk["type"] == "custom":
    payload = chunk["data"]
```

### 3.2 stream_events / astream_events

同步：

```python
stream = graph.stream_events(input, version="v3")
```

异步：

```python
stream = await graph.astream_events(input, version="v3")
```

然后按投影消费：

```python
for message in stream.messages:
    for delta in message.text:
        ...

final_state = stream.output
```

异步并发消费多个投影：

```python
stream = await graph.astream_events(input, version="v3")

async def consume_messages():
    async for message in stream.messages:
        async for delta in message.text:
            ...

async def consume_values():
    async for snapshot in stream.values:
        ...
```

### 3.3 两者怎么选

| 场景 | 推荐 |
|---|---|
| 新应用、前端 UI、希望清晰消费消息/工具/状态 | `stream_events(..., version="v3")` |
| 需要直接使用 `stream_mode`，或当前版本/代码更容易接入 | `stream(..., stream_mode=..., version="v2")` |
| 只想拿 LLM token | `stream_mode="messages"` 或 `stream.messages` |
| 想拿节点执行后 state 更新 | `stream_mode="updates"` 或 `stream.values` |
| 想从节点里主动发业务事件 | `stream_mode="custom"` |
| 想看 checkpoint、tasks、debug 级别信息 | LangGraph `stream_mode` 更直接 |

## 4. stream_mode 详解

LangGraph 的 `stream` / `astream` 支持多个 stream mode。

### 4.1 `values`

含义：

```text
每个 step 之后输出完整 state。
```

适合：

- 调试 Graph 状态。
- 观察每一步执行后 state 的全貌。
- 简单 demo。

不适合：

- 生产前端直接展示。
- state 很大时高频传输。

示例：

```python
for chunk in graph.stream(input, stream_mode="values", version="v2"):
    if chunk["type"] == "values":
        full_state = chunk["data"]
```

### 4.2 `updates`

含义：

```text
每个节点执行后，只输出该节点对 state 的增量更新。
```

适合：

- 展示 Agent 进度。
- 调试哪个节点更新了什么。
- 比 `values` 更轻量。

例如：

```python
for chunk in graph.stream(input, stream_mode="updates", version="v2"):
    if chunk["type"] == "updates":
        for node_name, update in chunk["data"].items():
            print(node_name, update)
```

在 WorkPilot 中可以用它观察：

```text
decide_retrieval
retrieve_knowledge
call_llm
build_response
```

但不建议把完整 update 直接发给前端，因为里面可能有内部状态、prompt、知识片段等不应暴露的信息。

### 4.3 `messages`

含义：

```text
从 Graph 内部所有 LLM 调用中流式输出 message chunk 和 metadata。
```

这是很多 Agent 应用做 `answer_delta` 的常见来源，但 WorkPilot 当前没有直接把全局
`messages` 流透传给前端。

示例：

```python
for chunk in graph.stream(input, stream_mode="messages", version="v2"):
    if chunk["type"] == "messages":
        message_chunk, metadata = chunk["data"]
        if message_chunk.content:
            print(message_chunk.content, end="", flush=True)
```

metadata 里通常能拿到当前 token 来自哪个 LangGraph 节点：

```python
metadata["langgraph_node"]
```

这点对 WorkPilot 很重要，因为我们图里不止一个 LLM 节点：

```text
decide_retrieval_node      # LLM 判断是否检索
rewrite_retrieval_query    # LLM 改写追问
summarize_messages_node    # LLM 摘要
call_llm_node              # 最终回答
```

所以不能把所有 `messages` token 都推给前端。要过滤：

```python
if metadata.get("langgraph_node") == "call_llm":
    yield {"type": "answer_delta", "delta": message_chunk.content}
```

否则前端可能看到内部路由判断、摘要内容、query rewrite 过程。

WorkPilot 实测还遇到一个额外问题：全局 `messages` 会监听图里的内部结构化 LLM 输出，例如
`decide_retrieval_node` 返回的 `RetrievalDecision`。这类 structured output 在流事件中可能进入
Pydantic 序列化路径，触发类似 `PydanticSerializationUnexpectedValue` 的 warning。

因此当前实现选择更可控的方式：

```text
graph.stream(..., stream_mode=["updates", "custom"])
call_llm_node 内部单独调用 llm_with_tools.stream(...)
get_stream_writer() 主动写出 {"type": "answer_delta", "delta": "..."}
```

这样 `answer_delta` 只来自最终回答节点，不会混入检索路由、追问改写、摘要或 rerank 的内部输出。

### 4.4 `custom`

含义：

```text
节点或工具内部主动发出的自定义事件。
```

在节点里使用：

```python
from langgraph.config import get_stream_writer

def retrieve_knowledge_node(state):
    writer = get_stream_writer()
    writer({
        "type": "step",
        "message": "正在检索知识库"
    })
    ...
```

调用时必须包含 `custom`：

```python
for chunk in graph.stream(input, stream_mode=["messages", "custom"], version="v2"):
    if chunk["type"] == "custom":
        payload = chunk["data"]
```

适合：

- 进度提示。
- 业务状态。
- 工具调用阶段说明。
- 检索进度。
- 文件处理进度。

WorkPilot 的前端执行过程事件更适合用 `custom`：

```text
正在判断是否需要检索知识库
正在改写追问
正在检索知识库
找到 3 条相关片段
正在生成回答
```

### 4.5 `checkpoints`

含义：

```text
输出 checkpoint 相关事件。
```

适合：

- 调试 LangGraph 持久化。
- 观察 checkpoint 保存。
- 做 time travel / branching 相关调试。

限制：

- 需要 graph 编译时配置 checkpointer。
- 不适合直接暴露给普通前端用户。

### 4.6 `tasks`

含义：

```text
输出 task start / finish / result / error 等任务生命周期事件。
```

适合：

- 调试复杂 graph。
- 观察节点任务何时开始、结束、失败。
- 排查并行或子图行为。

### 4.7 `debug`

含义：

```text
输出尽可能多的调试信息。
```

适合：

- 本地开发排障。
- 深入理解 LangGraph 执行细节。

不适合：

- 生产前端。
- 普通用户 UI。

因为它可能包含过多内部状态和敏感信息。

## 5. Event Streaming 投影详解

Event Streaming 的核心不是 `stream_mode`，而是“投影”。

它把底层事件整理成多个可消费视图。

### 5.1 `stream.messages`

用于消费模型消息流。

```python
stream = graph.stream_events(input, version="v3")

for message in stream.messages:
    for delta in message.text:
        print(delta, end="", flush=True)
```

可用内容通常包括：

```text
message.text        文本 delta 和最终文本
message.reasoning   reasoning / thinking 内容，取决于模型是否支持
message.tool_calls  工具调用参数 chunk 和最终工具调用
message.output      完成后的最终 AI message
message.node        该 message 来自哪个节点
```

### 5.2 `stream.values`

用于消费 state snapshot：

```python
for snapshot in stream.values:
    print(snapshot)
```

适合调试或内部监控。

### 5.3 `stream.output`

用于拿最终输出：

```python
final_state = stream.output
```

WorkPilot 最终写入 `agent_runs` 时仍然需要完整结果，所以即使前端已经通过 `answer_delta` 看到了实时文本，后端还是要在 `completed` 时保留完整 answer、steps、citations。

### 5.4 `stream.subgraphs`

用于观察子图或子 Agent。

适合：

- 多 Agent。
- Supervisor agent。
- 一个 Graph 调用另一个 Graph。
- 前端需要区分主 Agent 和子 Agent 的执行过程。

### 5.5 `stream.tool_calls`

LangChain Agent Event Streaming 中提供更面向工具执行生命周期的投影：

```text
tool call input
tool output delta
tool final output
tool error
```

适合前端展示：

```text
正在调用工具 get_current_time
工具返回：2026-06-05 15:30:00
```

### 5.6 `stream.extensions`

用于自定义 transformer 产生的应用级投影。

适合更成熟的产品化场景，例如：

- 检索进度。
- 文件处理进度。
- 自定义审计事件。
- UI 专用事件模型。

WorkPilot 当前不需要直接做 transformer，先用 `custom` 就能覆盖执行事件和回答增量。

## 6. `messages`、`updates`、`custom` 的核心区别

| 模式 | 谁产生 | 主要内容 | 适合前端展示吗 |
|---|---|---|---|
| `messages` | LLM 调用 | token / message chunk / metadata | 适合，但要过滤节点 |
| `updates` | Graph 节点执行后 | state 增量 | 不建议原样展示，适合调试 |
| `custom` | 节点或工具主动写出 | 自定义业务事件 | 最适合做可控执行过程展示 |
| `values` | Graph step 后 | 完整 state | 不建议原样展示 |
| `checkpoints` | checkpointer | checkpoint 事件 | 内部调试 |
| `tasks` | LangGraph runtime | task 生命周期 | 内部调试或高级监控 |
| `debug` | LangGraph runtime | 全量调试信息 | 只用于本地排障 |

## 7. 常见使用场景

### 7.1 展示 Agent 执行过程

推荐：

```python
stream_mode="custom"
```

节点里发：

```python
writer({"type": "step", "message": "正在检索知识库"})
```

前端展示：

```text
正在检索知识库
正在生成回答
```

### 7.2 展示最终回答逐段生成

通用推荐：

```python
stream_mode="messages"
```

只过滤最终回答节点：

```python
if metadata.get("langgraph_node") == "call_llm":
    yield {"type": "answer_delta", "delta": message_chunk.content}
```

WorkPilot 当前采用更收敛的节点内 streaming：只在 `call_llm_node` 内部调用
`llm_with_tools.stream(...)`，再通过 `custom` 写出 `answer_delta`。这样不依赖全局 `messages`
过滤，也不会监听到内部结构化 LLM 输出。

### 7.3 同时展示执行过程和流式回答

通用推荐：

```python
stream_mode=["messages", "custom"]
```

映射到前端事件：

```text
custom step      -> SSE event: step
messages chunk   -> SSE event: answer_delta
final state      -> SSE event: completed
```

WorkPilot 当前映射为：

```text
updates/custom step  -> SSE event: step
custom answer_delta  -> SSE event: answer_delta
updates final state  -> SSE event: completed
```

### 7.4 调试节点状态

推荐：

```python
stream_mode="updates"
```

只在开发环境使用，不要直接透传给前端。

### 7.5 调试 checkpoint / task / graph 细节

推荐：

```python
stream_mode=["checkpoints", "tasks", "debug"]
```

只适合开发和排障。

## 8. WorkPilot 当前怎么用

WorkPilot 当前目标：

```text
前端看到 Agent 执行过程
前端看到最终回答流式输出
backend 仍然负责鉴权、运行锁、审计和落库
ai-service 负责真实 LangGraph / LLM streaming
```

当前已落地的真实流式方案：

```python
for chunk in agent.stream(
    {
        "request": request,
        "stream_answer_enabled": True,
    },
    config={"configurable": {"thread_id": request.conversation_id}},
    stream_mode=["updates", "custom"],
):
    stream_mode, data = chunk
    if stream_mode == "custom" and data.get("type") == "answer_delta":
        yield data

    if stream_mode == "updates":
        ...
```

`call_llm_node` 内部负责真正的 LLM chunk streaming：

```python
writer = get_stream_writer()

for chunk in llm_with_tools.stream(llm_messages):
    delta = get_message_content_delta(chunk)
    if delta:
        writer({"type": "answer_delta", "delta": delta})
    merged_chunk = chunk if merged_chunk is None else merged_chunk + chunk

response = message_chunk_to_message(merged_chunk)
```

然后 ai-service `/agent/chat/stream` 输出 SSE 事件：

```text
event: step
data: {"message":"正在检索知识库"}

event: answer_delta
data: {"delta":"支付失败率升高可能与"}

event: completed
data: {"answer":"完整回答...","steps":[...],"citations":[...]}
```

backend 再通过 `AgentClient.streamChat(...)` 读取 ai-service SSE，并经 `AgentRunEventHub`
转发给前端。run 结束后，backend 仍会累计完整结果写入 `agent_runs`。

当前实现使用同步 `agent.stream(...)`，而不是 `agent.astream(...)`。原因是当前 checkpointer
实现没有异步 `aget_tuple(...)`，直接使用 `astream(...)` 会触发 `NotImplementedError`。
FastAPI `/agent/chat/stream` 因此使用同步生成器包裹 LangGraph stream。

## 9. WorkPilot 要特别注意的坑

### 9.1 不要把所有 LLM token 都推给前端

WorkPilot 有多个内部 LLM 调用：

```text
检索路由
query rewrite
摘要
最终回答
rerank
```

只有最终回答节点的 token 应该变成 `answer_delta`。

所以要通过 metadata 过滤：

```python
metadata.get("langgraph_node") == "call_llm"
```

### 9.2 不要展示隐藏推理链

官方文档提到 reasoning / thinking tokens，但产品上应该谨慎。

WorkPilot 前端应该展示：

```text
执行过程
工具调用
检索来源
回答生成
```

不应该默认展示：

```text
模型隐藏推理链
内部自我推理
安全策略判断
```

### 9.3 `updates` 和 `values` 可能包含敏感信息

Graph state 里可能包含：

```text
prompt
knowledge_context
conversation_summary
retrieval_query
工具结果
错误信息
```

不要直接把 `updates` / `values` 原样给前端。

### 9.4 `custom` 是产品 UI 最可控的进度事件

相比 `updates`，`custom` 更适合用户界面：

```python
writer({"type": "step", "message": "正在生成回答"})
```

你可以自己决定哪些事件给用户看、怎么措辞、是否脱敏。

### 9.5 最终结果仍然要落库

即使有 `answer_delta`，也需要最终 `completed`：

```text
answer_delta 负责实时体验
completed 负责最终一致性
agent_runs 负责历史、刷新恢复、审计和兜底
```

## 10. 总结

可以这样记：

```text
stream / astream:
    使用 stream_mode，适合直接操作底层 Graph streaming。

stream_events / astream_events:
    使用 typed projections，适合新应用和更清晰的前端消费模型。

messages:
    LLM token 流，适合 answer_delta。

custom:
    自定义业务事件，适合 step / progress。

updates:
    节点 state 增量，适合调试。

values:
    完整 state，适合调试。
```

WorkPilot 当前已落地路线：

```text
ai-service:
    agent.stream(..., stream_mode=["updates", "custom"])
    call_llm_node 内部使用 llm_with_tools.stream(...)
    通过 get_stream_writer() 写出 answer_delta

backend:
    代理 ai-service stream，转发 step / answer_delta / completed

frontend:
    EventSource 监听 answer_delta
    先写入前端 buffer，再平滑追加到 answer
```

如果后续确认当前 LangGraph / LangChain 版本完整支持 `stream_events(version="v3")`，可以再考虑把 ai-service 内部实现升级为 Event Streaming 投影模型。
