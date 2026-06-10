# LangGraph 工作流编排原理

## 1. 文档目的

本文档记录 WorkPilot 当前 LangGraph 工作流、核心概念、状态更新机制、节点和边的职责，以及后续扩展方向。

关于 LangGraph 短期记忆、checkpointer、多轮会话治理和长期记忆扩展的通用说明，参见：

```text
docs/langgraph-memory.md
```

LangGraph 用于将 Agent 的执行过程建模为状态图。它不是新的大模型，而是一个 Agent Runtime 编排框架：每个节点负责完成一个局部任务，节点之间通过边连接，整个图围绕共享状态逐步执行。

## 2. 当前入口

主要文件：

```text
ai-service/app/agent/state.py
ai-service/app/agent/nodes.py
ai-service/app/agent/workflow.py
ai-service/app/agent/tool_executor.py
```

FastAPI 接口调用：

```text
POST /agent/chat
-> run_agent(request)
-> agent.invoke(
     {"request": request},
     config={"configurable": {"thread_id": request.conversation_id}},
   )
-> AgentChatResponse
```

## 3. 当前工作流

```text
START
  -> reset_turn
  -> decide_retrieval
      -> 需要检索 -> rewrite_retrieval_query -> retrieve_knowledge
      -> 无需检索 -> prepare_prompt
  -> prepare_prompt
  -> summarize_messages
  -> call_llm
      -> 普通文本回答 -> build_response -> record_conversation -> END
      -> tool_calls -> execute_tools
      -> sensitive tool_call -> human_approval -> execute_approved_action -> call_llm
      -> 调用异常或空回答 -> fallback -> record_conversation -> END
  -> execute_tools
      -> 执行成功 -> call_llm
      -> 执行失败 -> fallback -> record_conversation -> END
```

Agent 对话阶段的知识检索固定在 ai-service 内完成。backend 只向 `/agent/chat` 发送
`conversation_id` 和 `message`，不会传递 `knowledge_context`。

## 4. StateGraph

工作流通过：

```python
agent_builder = StateGraph(AgentState)
```

创建。随后注册节点、边和条件边，最后执行：

```python
    agent = agent_builder.compile(checkpointer=checkpoint_saver)
```

Graph 结构在模块加载时编译一次。每次请求只需要调用：

```python
response = agent.invoke(
    {"request": request},
    config={"configurable": {"thread_id": request.conversation_id}},
)
```

避免每个请求重复构建和编译图。当前通过 checkpointer factory 创建 memory 或 Redis saver，
并将 `conversation_id` 映射为 LangGraph 的 `thread_id`。FastAPI lifespan 会在服务启动时初始化
配置指定的 saver，并重新编译 Graph；Redis 模式会执行 `RedisSaver.setup()`，服务关闭时释放连接。

## 5. AgentState

当前状态定义位于：

```text
ai-service/app/agent/state.py
```

核心字段：

| 字段 | 含义 |
|---|---|
| `request` | 初始聊天请求，包含 `conversation_id` 和用户问题 |
| `source_route` | 本轮信息来源，取值为 `rag`、`reuse_recent`、`tool`、`direct` |
| `tool_hint` | 当 `source_route=tool` 时建议使用的工具名，例如 `search_tickets` 或 `web_search` |
| `should_retrieve` | 是否需要执行知识库检索 |
| `retrieval_route` | 本轮检索路径，取值为 `search`、`skip`、`reuse_recent` |
| `retrieval_reason` | 检索路由的判断原因 |
| `retrieval_query` | query rewrite 生成的独立检索问题 |
| `knowledge_context` | 提供给回答 LLM 的知识片段 |
| `recent_knowledge_context` | 同一会话最近一次有效检索到的知识片段，供后续追问复用 |
| `conversation_history` | 最近若干轮精简问答历史，供检索路由和 query rewrite 使用 |
| `messages` | LLM 对话消息列表 |
| `conversation_summary` | 被摘要覆盖的较早对话内容 |
| `summary_message_count` | 已被摘要节点删除的消息数量 |
| `tool_rounds` | 已执行工具轮数 |
| `retrieval_error` | 可容忍的知识库检索异常 |
| `error` | 需要进入 fallback 的 LLM 或工具执行异常 |
| `answer` | 最终回答文本 |
| `citations` | 知识库引用 URI |
| `ticket_suggested` | 是否建议人工介入 |
| `steps` | 前端展示的执行步骤 |
| `pending_human_action` | 等待人工确认的敏感工具调用上下文 |
| `human_decision` | 前端 resume 回传的人工确认决策 |

响应 `steps` 会带上本轮检索观测信息：

```text
source_route=rag|reuse_recent|tool|direct
tool_hint=...
retrieval_route=search|skip|reuse_recent
retrieval_reason=...
retrieval_query=...
retrieval_error=...
```

其中 `tool_hint` 只在工具路由时出现，`retrieval_query` 只在进入检索链路并完成 query rewrite 后出现，`retrieval_error` 只在检索异常时出现。

`summarize_messages_node` 会在 `prepare_prompt_node` 之后、`call_llm_node` 之前执行。当 `messages`
超过 `AGENT_SUMMARY_TRIGGER_MESSAGES` 时，它会总结较早消息并返回 `RemoveMessage` 删除旧消息，
同时把摘要写入 `conversation_summary`。`call_llm_node` 会在发送给模型前临时插入一条
`SystemMessage("较早对话摘要：...")`，这条摘要消息不会写回 checkpoint。

其中 `messages` 和 `conversation_history` 会跨请求保留。`messages` 用于回答 LLM 的短期对话记忆；
`conversation_history` 默认只保存最近 5 轮精简问答，用于检索路由和 query rewrite。其余单轮状态会在
每次请求开始时由 `reset_turn_node` 重置，避免上一轮的知识片段、引用、错误或工具轮数污染下一轮。

`AgentState` 使用：

```python
class AgentState(TypedDict, total=False):
```

表示多数状态字段是执行过程中逐步补充的。只有：

```python
request: Required[AgentChatRequest]
```

是初始必填字段。

## 6. 状态更新机制

节点不需要返回完整状态，只返回局部更新：

```python
return {
    "should_retrieve": True,
    "retrieval_reason": "需要查询企业制度",
}
```

LangGraph 会将节点返回值合并到当前共享状态中。

普通字段默认采用覆盖语义：

```python
return {"error": None}
```

会覆盖旧的 `error`。

读取尚未保证存在的字段时，应使用默认值：

```python
state.get("tool_rounds", 0)
```

而不是直接：

```python
state["tool_rounds"]
```

## 7. messages reducer

消息字段使用：

```python
messages: Annotated[list[AnyMessage], add_messages]
```

`add_messages` 是 LangGraph 提供的消息 reducer。它会将节点返回的新消息追加到历史消息中，并按消息 ID 处理更新。

因此 `call_llm_node` 应只返回增量消息：

```python
return {"messages": [response]}
```

不能返回：

```python
return {"messages": [*messages, response]}
```

否则历史消息会被 reducer 再次追加，导致重复。

会话首轮的 prompt 节点返回 system prompt 和当前 user prompt：

```python
return {
    "messages": [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": "..."},
    ]
}
```

后续轮次只追加新的 user prompt，不重复添加 system prompt。

## 8. 节点职责

### 8.1 reset_turn_node

职责：

```text
在每轮请求开始时重置单轮状态
```

会被保留的会话状态：

```text
messages
conversation_history
```

会被重置的单轮状态包括：

```text
knowledge_context
retrieval_query
tool_rounds
retrieval_error
error
answer
citations
ticket_suggested
steps
```

### 8.2 decide_retrieval_node

职责：

```text
判断当前问题应该使用哪类信息来源
```

实现要点：

- 将最近精简对话历史、当前问题和 `recent_knowledge_context` 一起交给结构化 LLM 输出：

```python
class SourceRouteDecision(BaseModel):
    route: Literal["rag", "reuse_recent", "tool", "direct"]
    tool_hint: str | None
    should_reuse_recent_context: bool
    reason: str
```

- `route=rag` 时，进入 query rewrite 和真实检索链路。
- `route=reuse_recent` 且存在最近知识片段时，直接写入 `knowledge_context` 并跳过检索。
- `route=tool` 时，跳过 RAG，后续由 LLM 在可用工具中选择，例如 `search_tickets` 或 `web_search`。
- `route=direct` 时，跳过 RAG，直接进入 LLM 回答。
- 为兼容现有 LangGraph 结构，节点仍会把信息来源路由映射为 `should_retrieve`、`retrieval_route` 和 `retrieval_reason`。
- 路由模型异常时，保守降级为 `source_route=rag` 并执行检索，避免漏掉企业内部知识问题。
- 当前保留少量高置信 guardrail，例如明确工单查询和明确外部最新信息查询；后续新增工具时优先通过工具描述和 `SourceRouteDecision` 路由提示接入，不在主流程中无限堆硬规则。

### 8.3 rewrite_retrieval_query_node

职责：

```text
将多轮追问改写为可以独立用于知识库检索的完整问题
```

例如：

```text
历史：临时权限怎么申请？
追问：最长可以申请几天？
改写：临时权限最长可以申请几天？
```

节点已经接入检索链路：

```text
decide_retrieval -> rewrite_retrieval_query -> retrieve_knowledge
```

关闭 `RAG_QUERY_REWRITE_ENABLED`、没有历史对话或 rewrite 异常时，会降级为使用当前用户原始问题。

### 8.4 retrieve_knowledge_node

职责：

```text
执行 RAG 检索，写入 knowledge_context，并在命中时更新 recent_knowledge_context
```

检索链路：

```text
retrieval_query
-> query embedding
-> Qdrant TopK
-> 向量阈值过滤
-> LLM rerank
-> final_results
```

最近知识片段复用判断已经前移到 `decide_retrieval_node`。因此进入 `retrieve_knowledge_node` 时，
表示本轮确实需要一次新的 Qdrant 检索。

检索失败时写入：

```python
{
    "knowledge_context": [],
    "retrieval_error": "RuntimeError",
}
```

检索失败不会立即终止 Agent。模型仍然可以在无知识片段情况下回答，或者调用工具。

### 8.5 prepare_prompt_node

职责：

```text
构造 system prompt 和 user prompt
```

它将用户问题和 `knowledge_context` 组合成当前轮次的 user prompt。会话首轮额外写入 system
prompt，后续轮次只追加新的 user prompt。

### 8.6 call_llm_node

职责：

```text
调用绑定工具后的 LLM
```

核心逻辑：

```python
llm_with_tools = get_llm_model().bind_tools(list_tools())
response = llm_with_tools.invoke(messages)
return {"messages": [response], "error": None}
```

如果模型直接返回文本，后续进入 `build_response`。

如果模型返回 `tool_calls`，后续进入 `execute_tools`。

调用失败时只写入：

```python
{"error": "RuntimeError"}
```

由条件边进入 fallback。

### 8.7 human_approval_node

职责：

```text
对敏感写工具调用发起人工确认，并通过 LangGraph interrupt 暂停当前 graph
```

当前节点级人工确认样例是 `create_ticket`。当 LLM 返回需要人工确认的工具调用时，`route_after_llm`
会把流程路由到 `human_approval_node`。该节点会构造确认 payload：

```json
{
  "type": "human_interrupt",
  "actionType": "create_ticket",
  "toolCallId": "call-1",
  "message": "是否确认创建该工单？",
  "payload": {
    "title": "支付失败率升高",
    "description": "...",
    "priority": "HIGH"
  },
  "allowedDecisions": ["approve", "edit", "reject"]
}
```

随后调用 `interrupt(payload)`。第一次执行到这里时 graph 暂停，payload 会通过 SSE 事件传给前端。
前端确认后，backend 调用 ai-service `/agent/chat/resume/stream`，ai-service 使用
`Command(resume=decision)` 恢复同一个 `thread_id`。恢复后 `interrupt(...)` 返回前端传入的决策。

### 8.8 execute_approved_action_node

职责：

```text
根据人工确认决策执行或取消敏感写工具，并将结果作为 ToolMessage 交回 LLM
```

当前支持的决策：

```text
approve：按原 payload 执行
reject：取消执行，生成 cancelled 工具结果
edit：用人工编辑后的 payload 覆盖原 payload 后执行
```

该节点不硬编码单个工具，而是通过 `HUMAN_APPROVAL_TOOL_CONFIGS` 注册表获取工具、payload 归一化、
结果计数和结果 ID 观测字段。后续新增需要人工确认的写工具时，优先扩展注册表。

当前另一个写工具样例是 `update_ticket_status`。它没有走 `human_approval_node`，而是在工具函数内部直接调用
`interrupt(...)`。这种方式仍然会暂停同一个 graph，但暂停信号会先从工具函数抛到工具执行器，再交给
LangGraph runtime。

### 8.9 execute_tools_node

职责：

```text
执行 LLM 请求的白名单工具，并将 ToolMessage 追加到消息列表
```

当前最多执行一轮工具调用：

```python
MAX_TOOL_ROUNDS = 1
```

工具执行成功后：

```text
execute_tools -> call_llm
```

第二次 LLM 调用会读取工具结果并生成最终文本回答。

如果工具内部触发 `interrupt(...)`，LangGraph 会抛出 `GraphInterrupt` 作为暂停信号。`execute_tools_node`
必须单独放行该异常：

```text
GraphInterrupt -> 继续 raise -> LangGraph runtime 捕获 -> 输出 __interrupt__
```

普通 backend 调用失败不应直接抛穿 graph。当前工单相关工具会返回结构化失败结果，并由工具执行器封装成
`ToolMessage`，让 LLM 继续生成最终回答。

### 8.10 build_response_node

职责：

```text
将最终 LLM 文本转换为 AgentChatResponse 需要的字段
```

包括：

```text
answer
citations
ticket_suggested
steps
```

### 8.11 fallback_node

职责：

```text
在 LLM 或工具执行失败时返回可用的降级响应
```

如果存在知识片段，回退响应会包含最相关片段预览。如果没有知识片段，则明确说明 LLM 服务不可用且没有可用知识片段。

### 8.12 record_conversation_node

职责：

```text
在响应或 fallback 完成后记录当前轮精简问答历史
```

精简历史通过 reducer 追加，并根据 `RAG_QUERY_REWRITE_HISTORY_LIMIT` 限制保留轮数，避免
checkpointer 状态无限增长。

## 9. 边与条件边

### 普通边

普通边固定连接两个节点：

```python
agent_builder.add_edge("prepare_prompt", "summarize_messages")
agent_builder.add_edge("summarize_messages", "call_llm")
```

### 条件边

条件边根据共享状态决定下一节点：

```python
agent_builder.add_conditional_edges(
    "call_llm",
    route_after_llm,
    ["human_approval", "execute_tools", "build_response", "fallback"],
)
```

路由函数只负责返回目标节点名称：

```python
def route_after_llm(state: AgentState) -> str:
    ...
    return "execute_tools"
```

路由函数不应执行复杂业务逻辑。复杂逻辑应放在节点中，保持状态图易于理解和测试。

## 10. START 与 END

`START` 和 `END` 是 LangGraph 的特殊节点：

```python
agent_builder.add_edge(START, "reset_turn")
agent_builder.add_edge("build_response", "record_conversation")
agent_builder.add_edge("fallback", "record_conversation")
agent_builder.add_edge("record_conversation", END)
```

`START` 表示图的入口，`END` 表示一次执行完成。

## 11. invoke 返回值

调用：

```python
response = agent.invoke(
    {"request": request},
    config={"configurable": {"thread_id": request.conversation_id}},
)
```

返回的是执行结束后的完整 `AgentState`，例如：

```python
{
    "request": request,
    "should_retrieve": True,
    "retrieval_reason": "需要查询企业流程",
    "knowledge_context": [...],
    "messages": [...],
    "answer": "...",
    "citations": [...],
    "ticket_suggested": False,
    "steps": [...],
}
```

注意：`TypedDict` 只声明状态结构，不会自动为所有字段创建默认值。未被节点写入的可选字段可能不存在。

## **12. 与手写工具循环的关系**

项目最初在 `llm_client.answer()` 中手写：

```text
LLM -> tool_calls -> 执行工具 -> ToolMessage -> LLM
```

**LangGraph 将这个过程拆为：（直接通过添加edge控制）**

```text
call_llm -> execute_tools -> call_llm
```

这样可以更清晰地插入：

- 权限判断。
- 人工确认。
- 审计日志。
- 重试。
- 超时。
- 多工具循环。
- 状态持久化。

## 13. 当前限制

1. `messages` 已接入 LLM 输入窗口裁剪和较早消息摘要，并已完成 Redis checkpointer 下的跨重启恢复、会话隔离、TTL 和读取续期验证。
2. 代码和 `ai-service/.env.example` 默认 `CHECKPOINTER_PROVIDER=memory`；部署或本地 Redis 联调时，
   在 `ai-service/.env` 中切换为 `redis`。Redis 模式已支持跨进程恢复、TTL 和读取续期。
3. query rewrite 当前使用通用 LLM，后续可根据延迟和成本切换为更轻量的模型。
4. 普通工具最多执行一轮；当前已接入 `get_current_time`、`search_tickets`、`web_search` 和 `update_ticket_status`。工具类问题会通过信息来源路由跳过 RAG，并在 `steps` 中展示 `source_route`、`tool_hint` 和跳过原因。
5. 写操作工具已完成节点级人工确认样例 `create_ticket`，并新增工具内部 interrupt 样例 `update_ticket_status`；后续更多写工具仍需要逐个补权限、审计、幂等和失败补偿。
6. 前端已能展示 run 历史、步骤、引用和人工确认卡片；更细粒度的真实节点轨迹落库仍未完成。

## 14. 后续扩展方向

### 短期

1. 补充人工确认体验，例如历史 run 中展示本轮发生过人工确认、确认结果和编辑后的 payload 摘要。
2. 稳定现有 `rag / reuse_recent / tool / direct` 信息来源路由，继续用真实前端问题做回归验证。
3. 为状态图补充真实节点执行轨迹，并评估是否落库用于审计和回放。

### 中期

1. 继续扩展需要人工确认的写工具，例如关闭工单、写入知识库或其他受控业务变更。
2. 增加工具级超时、重试、调用次数限制和审计日志。
3. 根据工具复杂度评估是否迁移到 LangChain `create_agent`。
4. 评估是否将工具调用结果写入更细粒度的 Agent 执行轨迹。

### 长期

1. 将 Agent 状态和业务审计轨迹持久化到数据库。
2. 增加权限感知工具调用。
3. 增加工作流版本管理。
4. 对复杂任务增加子图和并行节点。
