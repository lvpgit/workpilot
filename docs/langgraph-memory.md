# LangGraph 记忆机制：短期记忆、多轮会话与长期扩展

## 1. 文档目的

本文档说明 LangGraph 中的记忆机制，重点覆盖：

- 短期记忆的底层原理。
- `thread_id`、State、checkpointer 和 checkpoint 的关系。
- 多轮会话中如何保存、恢复和治理上下文。
- reducer、单轮状态清理、上下文窗口控制等常见注意事项。
- 长期记忆与短期记忆的职责边界。
- WorkPilot 当前实现方式和后续扩展方向。

本文以通用知识为主。WorkPilot 的落地实现单独放在后文，避免将框架原理和项目约定混在一起。

## 2. 先区分两类记忆

LangGraph 将记忆分为两个主要范围：

| 类型 | 范围 | 典型内容 | 核心载体 |
|---|---|---|---|
| 短期记忆 | 单个会话或 thread | 当前对话消息、任务进度、工具结果、临时状态 | Graph State + checkpointer |
| 长期记忆 | 跨会话、跨 thread | 用户偏好、稳定事实、经验、规则、历史摘要 | Store |

短期记忆也可以称为 thread-scoped memory。它解决的是：

```text
同一段对话中的下一轮请求，如何恢复上一轮上下文？
```

长期记忆解决的是：

```text
用户新建了另一个会话，Agent 如何仍然知道他的稳定偏好或历史经验？
```

这两个问题不能只靠一个不断增长的消息列表解决。短期记忆和长期记忆应采用不同的数据结构、生命周期和治理策略。

## 3. 短期记忆的核心模型

### 3.1 State 是运行时共享状态

LangGraph 工作流围绕一个 State 执行。State 通常使用 `TypedDict` 声明：

```python
from typing import Annotated, TypedDict
from langchain_core.messages import AnyMessage
from langgraph.graph.message import add_messages


class AgentState(TypedDict, total=False):
    messages: Annotated[list[AnyMessage], add_messages]
    answer: str
    error: str | None
```

每个节点只需要返回局部更新：

```python
def call_model_node(state: AgentState) -> dict:
    response = model.invoke(state["messages"])
    return {"messages": [response]}
```

LangGraph 会根据字段的更新规则合并节点返回值。

### 3.2 checkpointer 将 State 保存为 checkpoint

只定义 State 还不等于拥有跨请求记忆。要在不同请求之间恢复状态，需要在编译 Graph 时传入 checkpointer：

```python
from langgraph.checkpoint.memory import InMemorySaver

checkpointer = InMemorySaver()
graph = builder.compile(checkpointer=checkpointer)
```

checkpointer 会在 Graph 执行过程中保存状态快照。官方文档将这些快照称为 checkpoint。

checkpoint 不只是最终结果。LangGraph 会在 super-step 边界保存状态，因此它还支持：

- 多轮会话恢复。
- 人工确认后继续执行。
- 失败后的恢复。
- 查看历史状态。
- 回放或分叉历史执行路径。

需要区分两个概念：

- checkpointer 是编译 Graph 时传入的状态保存器，例如 `InMemorySaver`、Redis saver 或 PostgreSQL saver。
- checkpoint 是 Graph 执行过程中由 checkpointer 写入的某一次状态快照。

因此，不是“每个 node 都创建一个 checkpointer”。checkpointer 通常在应用启动或 Graph 编译时创建一次，
然后随编译后的 Graph 复用。每次 `invoke()` 执行时，LangGraph 会根据 `thread_id` 使用同一个 checkpointer
读取和写入该 thread 的 checkpoint。

节点本身只返回 State 增量。LangGraph 在节点执行完成后按 reducer 合并这些增量，并在 super-step 边界写入
checkpoint。一个 super-step 里可能只有一个节点，也可能包含多个可并行节点，所以更准确的说法是：
checkpoint 通常按 Graph 执行步保存，而不是由每个 node 自己创建或直接保存。

### 3.3 thread_id 是会话状态的索引

启用 checkpointer 后，每次调用 Graph 都应传入 `thread_id`：

```python
config = {
    "configurable": {
        "thread_id": "conversation-123",
    },
}

graph.invoke(
    {"messages": [{"role": "user", "content": "你好"}]},
    config=config,
)
```

同一个 `thread_id` 会恢复同一个会话的状态。不同 `thread_id` 应互相隔离。

可以将它理解为：

```text
thread_id -> 一条会话的 checkpoint 历史
```

如果缺少 `thread_id`，checkpointer 无法判断应该加载或保存哪一条会话状态。

### 3.4 有无 checkpointer 时，多轮调用的行为不同

理解短期记忆最直接的方法，是对比两种运行方式。

#### 不配置 checkpointer

Graph 内部的 State 仍然存在，但它只服务于当前这一次 `invoke()`：

```python
graph = builder.compile()
graph.invoke({"messages": [{"role": "user", "content": "第一轮问题"}]})
graph.invoke({"messages": [{"role": "user", "content": "第二轮问题"}]})
```

第一次调用结束后，LangGraph 不会自动保存 State。第二次调用是新的独立执行，除非调用方手动重新传入历史消息，
否则节点看到的 `state["messages"]` 不会包含第一轮内容。

可以简化理解为：

```text
invoke A
-> 创建本次运行的 State
-> 节点之间共享和更新 State
-> 运行结束后不自动保留

invoke B
-> 重新从本次输入创建 State
-> 不知道 invoke A 的历史
```

因此，不配置 checkpointer 不代表 Graph 节点之间没有 State，而是不同 `invoke()` 之间没有自动恢复能力。

#### 配置 checkpointer

编译 Graph 时传入 checkpointer，并在调用时传入相同的 `thread_id`：

```python
graph = builder.compile(checkpointer=checkpointer)
config = {"configurable": {"thread_id": "conversation-123"}}

graph.invoke(
    {"messages": [{"role": "user", "content": "第一轮问题"}]},
    config=config,
)
graph.invoke(
    {"messages": [{"role": "user", "content": "第二轮问题"}]},
    config=config,
)
```

第二次调用开始时，LangGraph 会先读取该 `thread_id` 最新的 checkpoint，将上一轮 State 恢复为本轮执行的基础状态，
再合并本轮输入。运行结束后，新的状态快照会继续保存到 checkpointer。

可以简化理解为：

```text
invoke A(thread_id)
-> 读取 checkpoint：首次调用时通常为空
-> 合并本轮输入
-> 执行 Graph
-> 保存新的 checkpoint

invoke B(相同 thread_id)
-> 读取 invoke A 保存的 checkpoint
-> 恢复上一轮 State
-> 合并本轮输入
-> 执行 Graph
-> 保存新的 checkpoint
```

默认恢复路径关注的是同一 `thread_id` 的最新 checkpoint。历史 checkpoint 仍可用于调试、回放或分叉，
但普通多轮对话的下一次 `invoke()` 会基于最新 checkpoint 继续执行。

如果使用 `InMemorySaver`，checkpoint 只存在于当前进程内，服务重启后会丢失。

如果使用 Redis、PostgreSQL 等持久化 checkpointer，服务重启后的第一次调用仍然可以根据 `thread_id`
读取之前保存的 checkpoint，恢复此前 State。这里的“第一次调用”只是新进程启动后的首次调用，
并不是该 thread 的首轮对话。

#### 为什么 messages 会持续增加

checkpointer 负责保存和恢复 State，reducer 负责决定旧值与新值如何合并。两者职责不同。

如果 `messages` 使用追加式 reducer：

```python
messages: Annotated[list[AnyMessage], add_messages]
```

那么每次恢复上一轮 State 后，本轮新增的 user、assistant 和 tool 消息会继续追加到已有 `messages`。
因此，同一个 thread 的 `messages` 会随着对话轮次增加。

```text
checkpointer 恢复历史 messages
+ add_messages 追加本轮增量消息
-> messages 持续增长
```

这正是上下文治理必须处理的问题。需要分别考虑：

1. checkpoint 中长期保存多少状态。
2. `messages` channel 中实际保留多少消息。
3. 每次调用 LLM 时，从 State 中选取多少上下文。

这三个范围可以不同，不应默认把 checkpoint 中的全部消息永久传给模型。

### 3.5 checkpoint 是状态历史，不是业务数据库记录

checkpoint 的主要用途是恢复 Agent Runtime 状态。它通常包含：

- 当前 State 的值。
- 下一步待执行节点。
- checkpoint 元数据。
- 节点执行任务和异常信息。
- 中断信息。

业务审计、用户可见聊天记录、工单记录仍应按业务需要写入独立数据库。不要把 checkpoint 当作业务数据模型的唯一来源。

## 4. reducer 决定状态如何合并

### 4.1 普通字段默认覆盖

没有 reducer 的字段使用覆盖语义：

```python
class State(TypedDict, total=False):
    answer: str
```

节点返回：

```python
return {"answer": "新的回答"}
```

旧值会被新值覆盖。

### 4.2 messages 通常使用 add_messages

对话消息需要追加，而不是覆盖：

```python
from typing import Annotated
from langchain_core.messages import AnyMessage
from langgraph.graph.message import add_messages


class State(TypedDict, total=False):
    messages: Annotated[list[AnyMessage], add_messages]
```

节点只返回增量消息：

```python
return {"messages": [response]}
```

不要返回完整历史：

```python
return {"messages": [*state["messages"], response]}
```

否则 reducer 会再次追加已有消息，造成重复。

### 4.3 自定义 reducer 适合受控历史

不是所有历史都应该无限增长。可以为精简历史定义自定义 reducer：

```python
from typing import Annotated, TypedDict


class ConversationTurn(TypedDict):
    user_message: str
    assistant_answer: str


def keep_recent_turns(
    current: list[ConversationTurn],
    updates: list[ConversationTurn],
) -> list[ConversationTurn]:
    return [*current, *updates][-5:]


class State(TypedDict, total=False):
    conversation_history: Annotated[list[ConversationTurn], keep_recent_turns]
```

这种模式适合 query rewrite、检索路由和意图判断。它比直接把完整工具消息、知识片段和模型输出全部塞给路由模型更可控。

## 5. 多轮会话的推荐工作流

一个常见的多轮 Agent 流程如下：

```text
START
  -> reset_turn
  -> decide_route
      -> 无需检索 -> prepare_prompt
      -> 需要检索 -> rewrite_query -> retrieve
  -> prepare_prompt
  -> call_model
      -> 有工具调用 -> execute_tools -> call_model
      -> 普通回答 -> build_response
      -> 异常 -> fallback
  -> record_conversation
  -> END
```

### 5.1 每轮开始时重置临时状态

checkpointer 会恢复上一轮 State。并不是所有字段都应该跨轮保留。

建议增加 `reset_turn` 节点：

```python
def reset_turn_node(_: AgentState) -> dict:
    return {
        "knowledge_context": [],
        "citations": [],
        "answer": "",
        "error": None,
        "tool_rounds": 0,
    }
```

通常应跨轮保留：

- `messages`
- 精简后的 `conversation_history`
- 当前任务仍需要延续的显式状态

通常应每轮重置：

- 当前轮检索结果
- 当前轮引用
- 当前轮回答
- 当前轮异常
- 当前轮工具调用次数
- 当前轮临时变量

如果不清理，常见问题包括：

- 上一轮引用错误地显示在下一轮。
- 上一轮工具调用次数导致下一轮无法调用工具。
- 上一轮异常状态让下一轮直接进入 fallback。
- 上一轮知识片段污染新的主题。

### 5.2 首轮写入 system prompt，后续只追加 user prompt

启用消息记忆后，system prompt 通常只需在首轮加入：

```python
messages = []
if not state.get("messages"):
    messages.append({"role": "system", "content": SYSTEM_PROMPT})

messages.append({
    "role": "user",
    "content": build_user_prompt(current_message),
})

return {"messages": messages}
```

后续轮次如果重复追加 system prompt，会增加 Token 消耗，也可能让上下文结构混乱。

### 5.3 为检索维护精简历史

回答 LLM 和检索路由的上下文目标不同：

| 场景 | 更适合的上下文 |
|---|---|
| 最终回答 | 完整消息历史、工具结果、知识片段 |
| 检索路由 | 最近若干轮精简问答 |
| Query rewrite | 最近若干轮精简问答 + 当前问题 |

例如：

```text
第一轮：临时权限怎么申请？
第二轮：最长可以申请几天？
```

第二轮直接检索“最长可以申请几天？”可能缺少主题。Query rewrite 应输出：

```text
临时权限最长可以申请几天？
```

然后再执行：

```text
retrieval_query
-> embedding
-> vector search
-> rerank
-> final context
```

rewrite 失败时应降级为当前原始问题，避免整个问答链路不可用。

## 6. Checkpointer 的选择

### 6.1 InMemorySaver

```python
from langgraph.checkpoint.memory import InMemorySaver

graph = builder.compile(checkpointer=InMemorySaver())
```

适用场景：

- 本地开发。
- 单元测试。
- 学习 LangGraph 行为。
- 短时间联调。

限制：

- 进程重启后状态丢失。
- 多实例部署时无法共享状态。
- 内存占用会随着 thread 和 checkpoint 数量增长。
- 不适合作为生产环境持久化方案。

### 6.2 数据库型 checkpointer

生产环境通常应选择数据库型 checkpointer，例如 PostgreSQL、Redis 或其他官方集成提供的实现。

常见 Python 集成：

| 后端 | 安装包 | 适用场景 |
|---|---|---|
| In-memory | `langgraph-checkpoint` | 本地开发和测试 |
| SQLite | `langgraph-checkpoint-sqlite` | 本地持久化、单机实验 |
| PostgreSQL | `langgraph-checkpoint-postgres` | 生产环境持久化 |
| Redis | `langgraph-checkpoint-redis` | 低延迟共享状态、生产环境持久化 |
| MongoDB | `langgraph-checkpoint-mongodb` | 已使用 MongoDB 的系统 |

注意事项：

- 根据同步或异步 Graph 调用方式选择对应 Saver。
- 数据库型实现通常需要执行 `setup()` 或迁移步骤。
- 迁移建议作为独立部署步骤，不要依赖并发服务启动时抢跑。
- 为会话设置 TTL、归档或清理策略。
- 监控 checkpoint 数量、平均大小和写入延迟。

### 6.3 Serializer

checkpointer 需要序列化 State 中的值。默认 serializer 可以处理常见 LangChain、LangGraph 和基础 Python 类型。

实践建议：

- State 尽量保存结构化、可序列化的小对象。
- 避免将数据库连接、网络客户端、文件句柄等运行时对象放入 State。
- 避免默认使用 pickle 兜底保存不受信任内容。
- 自定义类型需要确认 serializer 是否支持，并补充恢复测试。

### 6.4 子图

父图编译时传入的 checkpointer 会自动传播给子图。只有在需要为子图声明特殊持久化行为时，
才应单独配置子图 checkpointer。

## 7. 短期记忆治理

### 7.1 消息历史不能无限增长

配置 checkpointer 后，同一个 thread 会在新一轮调用开始时恢复上一轮 State。如果 `messages` 使用
`add_messages`，本轮消息还会追加到恢复后的列表中。因此，即使每一轮只增加少量消息，
长对话的 `messages` 仍会持续增长。

持久化 checkpointer 会让这个问题更加明显：服务重启不会自动清空历史。只要 checkpoint 尚未过期，
新进程仍会恢复此前消息。

即使 checkpoint 可以保存完整 State，LLM 上下文窗口仍然有限。长对话会带来：

- Token 成本持续上升。
- 响应延迟增加。
- 重要信息被噪声淹没。
- 超过模型上下文窗口。
- checkpoint 存储膨胀。

常见治理策略：

1. Trim：只保留最近若干消息或限定 Token 数。
2. Delete：从 State 中永久删除不再需要的消息。
3. Summarize：将较早消息总结为摘要，再保留近期原始消息。
4. Filter：只将当前任务需要的消息传入模型。
5. Split：将稳定事实提取到长期记忆，不长期堆积在 thread 消息里。

### 7.2 区分保存状态和模型输入

checkpoint 中保存了某个字段，不代表每次调用模型都必须传入该字段。

可以：

- 在 State 中保留完整执行轨迹。
- 调用回答 LLM 时只选择必要消息。
- 调用路由模型时只传精简历史。
- 调用检索时只传 rewrite 后的 query。

这是控制上下文质量的重要手段。

### 7.3 控制 checkpoint 存储增长

LangGraph 默认会在每个 super-step 保存各个 State channel 的完整值。对于长时间运行的 thread，
即使单轮消息很小，checkpoint 历史也会持续增长。

WorkPilot 当前的摘要策略控制的是“最新 State 继续增长”的问题：`summarize_messages_node` 会把较早消息写入
`conversation_summary`，并通过 `RemoveMessage` 从当前 `messages` channel 删除已被摘要覆盖的旧消息。
本次 Graph 执行后保存的新 checkpoint，就会基于这个已经摘要和删除过的 State。

这不会回头修改已经保存过的旧 checkpoint。也就是说，摘要发生之前的历史 checkpoint 里仍可能保留完整消息记录。
但是下一轮对话恢复时，LangGraph 默认读取的是最新 checkpoint；只要最新 checkpoint 中的 `messages` 已经裁剪，
后续新增 checkpoint 就会在这份较小的 State 基础上继续追加消息，而不是重新基于更早的完整历史追加。

可以简化理解为：

```text
旧 checkpoint A：messages 很长
-> 本轮执行 summarize_messages_node
-> conversation_summary 保存较早内容
-> RemoveMessage 删除当前 State 中已摘要的旧 messages
-> 保存最新 checkpoint B：messages 变短，conversation_summary 存在

下一轮 invoke
-> 默认读取最新 checkpoint B
-> 在较短 messages 基础上追加本轮消息
-> 保存 checkpoint C
```

因此，摘要和删除消息主要用于阻止最新状态继续无限膨胀；历史 checkpoint 的存储体积仍需要依赖 TTL、归档或清理策略治理。

Redis checkpointer 的 TTL 配置负责治理 checkpoint 的生命周期。WorkPilot 当前传入：

```python
ttl = {
    "default_ttl": config.checkpoint_ttl_minutes,
    "refresh_on_read": config.checkpoint_refresh_on_read,
}
```

`default_ttl` 表示 Redis checkpoint 相关 key 的默认过期时间，单位是分钟。当前默认值为 `10080`，
也就是 7 天。它会作用在 checkpoint、checkpoint write、latest pointer 以及相关 registry key 上。
这不是“一个会话最多保存多少条 checkpoint”的数量限制，而是“每条 checkpoint 相关 key 最多保留多久”的时间限制。

例如同一个 `thread_id` 下面可能存在多条历史 checkpoint：

```text
checkpoint A
checkpoint B
checkpoint C
checkpoint D  # 最新
```

每条 checkpoint 相关 key 都会按写入或刷新时间拥有自己的 TTL。普通多轮对话下一次执行时，
LangGraph 默认读取最新 checkpoint，例如 `D`。更早的 `A/B/C` 主要用于历史查看、调试、回放或分叉，
如果之后不再被读取或刷新，会按各自 TTL 自然过期。

`refresh_on_read=true` 表示读取 checkpoint 时刷新它以及相关 write/registry key 的 TTL。它的作用是让活跃会话续期：

```text
某会话 checkpoint 还剩 1 天过期
-> 用户继续使用同一个 conversation_id
-> LangGraph 读取该 thread 的最新 checkpoint
-> 被读取的 checkpoint 及相关 key TTL 刷新回 default_ttl
```

因此可以简化理解为：

```text
default_ttl       -> 不活跃 checkpoint 到期自动清理
refresh_on_read   -> 活跃会话读取时自动续期
summarize_messages_node -> 最新 State 不继续无限变大
```

这三者互补，但职责不同。TTL 和读取续期控制 Redis 中 checkpoint key 的保留时间；
摘要控制最新 State 里的 `messages` 大小；它们都不是 checkpoint 数量上限。如果需要严格限制某个会话保留多少条
历史 checkpoint，还需要额外的清理、归档或 saver 层策略。

治理手段包括：

- 限制 thread 生命周期。
- 为 checkpoint 设置 TTL 或归档策略。
- 定期清理过期会话。
- 减少 State 中不必要的大字段。
- 对 append-heavy channel 评估增量存储。

官方文档提供了 `DeltaChannel` 作为可选优化：它只保存增量，减少重复写入完整累积值的成本。
当前该能力要求 `langgraph>=1.2`，并且仍属于 beta。采用前应单独验证读取延迟、兼容性和迁移路径。

### 7.4 thread_id 必须隔离且不可随意复用

`thread_id` 是短期记忆的索引。错误复用会导致串线：

```text
用户 A 的 thread_id 被用户 B 复用
-> 用户 B 读取到用户 A 的会话上下文
```

实践建议：

- 使用不可预测的 ID，例如 UUID。
- 服务端校验当前用户是否有权访问该 thread。
- 不要只信任前端提交的 `thread_id`。
- 多租户场景应同时校验 tenant、user 和 thread 的归属关系。
- “新建会话”应生成新的 `thread_id`。
- “清除会话”应删除或失效对应 checkpoint。

### 7.5 并发调用需要显式设计

同一个 thread 同时收到多个请求时，可能出现状态竞争：

- 两个请求都基于同一个旧 checkpoint 开始。
- 后完成的请求覆盖或合并前一个请求结果。
- 消息顺序与用户实际操作顺序不一致。

常见策略：

- 对同一 `thread_id` 串行执行。
- 为请求增加版本号或幂等键。
- 在业务层做乐观锁或队列化。
- 明确是否允许并行分支，并为分支使用独立 thread。

### 7.6 工具调用和 fallback 也要进入记忆设计

工具消息属于对话上下文的一部分。需要考虑：

- 工具结果是否应跨轮保留。
- 工具返回是否包含敏感信息。
- 工具异常是否只影响当前轮。
- 写操作工具是否需要人工确认。
- fallback 回答是否应被记录到精简历史。

推荐做法：

- 工具结果按需进入 `messages`。
- 当前轮工具计数在下一轮重置。
- 敏感工具输出在写入 checkpoint 前脱敏或裁剪。
- fallback 可以记录，但应避免将临时故障描述提炼为长期事实。

## 8. 状态查看与调试

启用 checkpointer 后，可以读取 thread 最新状态：

```python
config = {"configurable": {"thread_id": "conversation-123"}}
snapshot = graph.get_state(config)
print(snapshot.values)
```

也可以查看历史 checkpoint：

```python
history = list(graph.get_state_history(config))
```

调试时重点检查：

- `messages` 是否重复追加。
- `thread_id` 是否正确传递。
- 当前轮临时状态是否重置。
- reducer 是否符合预期。
- Query rewrite 是否使用了正确历史。
- 检索器是否收到 rewrite 后的 query。
- 不同 thread 是否隔离。

## 9. 长期记忆：后续扩展

### 9.1 长期记忆不是更长的聊天记录

长期记忆用于跨 thread 保存稳定、有复用价值的信息。例如：

- 用户偏好：回答风格、语言、常用系统。
- 业务事实：用户所属部门、授权范围。
- 经验记忆：过去解决某类故障的有效步骤。
- 程序性知识：组织约定、Agent 操作规则。

不要把完整聊天记录直接当作长期记忆。长期记忆需要提取、分类、去重、更新和权限控制。

### 9.2 Store 是长期记忆的核心载体

LangGraph 使用 Store 保存跨 thread 信息。Store 中的数据通常按 namespace 和 key 组织：

```python
namespace = (user_id, "preferences")
memory_key = "response-style"
memory_value = {
    "language": "zh-CN",
    "tone": "concise",
}

store.put(namespace, memory_key, memory_value)
```

不同 thread 可以通过同一个用户 namespace 读取这些记忆。

### 9.3 长期记忆的常见分类

| 类型 | 含义 | 示例 |
|---|---|---|
| Semantic memory | 稳定事实和偏好 | 用户偏好中文简洁回答 |
| Episodic memory | 历史事件和经验 | 上次支付故障通过切换网关恢复 |
| Procedural memory | 可复用规则和流程 | 高风险写操作必须人工确认 |

### 9.4 长期记忆写入策略

长期记忆写入可以发生在：

| 时机 | 优点 | 风险 |
|---|---|---|
| Hot path，同步写入 | 新记忆立即可用 | 增加请求延迟，容易误写 |
| Background，后台整理 | 可批量去重、审核和总结 | 新记忆不会立即可见 |

生产环境通常需要：

- 明确哪些信息允许写入长期记忆。
- 对个人信息和敏感数据做权限控制。
- 保存来源、更新时间和置信度。
- 支持用户查看、修改和删除。
- 设计过期、冲突合并和审计策略。
- 避免将模型猜测当成事实写入。

## 10. WorkPilot 当前实现

WorkPilot 当前只实现短期记忆，没有接入长期 Store。

### 10.1 当前短期记忆

```text
conversation_id
-> LangGraph thread_id
-> memory 或 Redis checkpointer
-> invoke() 前自动恢复该 thread 的最新 State
-> Graph 执行后自动保存新的 checkpoint
```

当前会跨轮保存：

- `messages`
- `conversation_history`

当前每轮会重置：

- `knowledge_context`
- `retrieval_query`
- `citations`
- `answer`
- `error`
- `retrieval_error`
- `tool_rounds`
- `steps`

当前行为与通用机制一致：

- 不配置 checkpointer 时，每次 `invoke()` 都是独立运行，无法自动恢复上一轮 `messages`。
- 使用 memory provider 时，同一 ai-service 进程内可以恢复 State，但服务重启后状态丢失。
- 使用 Redis provider 时，只要 checkpoint 未过期，即使 ai-service 重启，相同 `conversation_id`
  仍会恢复此前 State。
- 当前 `messages` 使用 `add_messages`，历史会随着对话持续追加。WorkPilot 已接入两层治理：
  `call_llm_node` 调用模型前会构建受控 LLM 输入窗口；`summarize_messages_node` 会把较早消息压缩到
  `conversation_summary`，并用 `RemoveMessage` 删除最新 State 中被摘要覆盖的旧消息。

### 10.2 当前多轮 RAG

```text
当前问题 + 最近精简历史
-> decide_retrieval
-> rewrite_retrieval_query
-> retrieval_query
-> embedding
-> Qdrant
-> rerank
-> 回答 LLM
```

精简历史轮数通过环境变量控制：

```text
RAG_QUERY_REWRITE_HISTORY_LIMIT=5
```

Query rewrite 可关闭：

```text
RAG_QUERY_REWRITE_ENABLED=true
```

Redis checkpointer 已完成可配置运行时接入：

- 已增加独立 `redis:8.2.6` 服务，开启 AOF 持久化。
- 已验证 RedisJSON 与 RediSearch 能力。
- 已增加 `langgraph-checkpoint-redis==0.4.1` 依赖和连接、TTL、读取续期配置。
- FastAPI lifespan 会在启动时执行 `RedisSaver.setup()` 并重新编译 Graph，在关闭时释放连接。
- Redis 不可用时启动失败，不会静默降级到进程内 checkpointer。
- 代码和 `ai-service/.env.example` 中的默认 provider 仍为 `memory`，部署或本地 Redis 联调时通过
  `CHECKPOINTER_PROVIDER=redis` 启用持久化；本地实际运行值以 `ai-service/.env` 为准。
- `/health` 会返回 `checkpointerProvider`、`checkpointerReady`、`checkpointTtlMinutes`
  和 `checkpointRefreshOnRead`，但不会暴露 Redis URL 或密码。

### 10.3 当前限制

1. 默认 `memory` provider 仅适用于开发和测试；生产环境应切换为 `redis`。
2. Redis provider 已支持跨 ai-service 重启和多实例共享 checkpoint，但同一 `thread_id` 的并发写入仍需治理。
3. Redis checkpoint 已配置 TTL 和读取续期，但尚未提供绑定用户身份的服务端清理接口。
4. `messages` 已接入输入窗口裁剪和摘要删除策略，但仍需要 Redis 模式下的真实长对话、跨重启和前端联调验收。
5. 当前没有跨 thread 的长期 Store。
6. 前端“新建会话”会生成新 ID，但尚未提供服务端 checkpoint 清理接口。

## 11. WorkPilot 后续建议

### 短期

1. 用 Redis checkpointer 做真实长对话验收，确认摘要后的 `messages` 不再无限增长，且跨重启后 `conversation_summary` 可恢复。
2. 用前端做真实长对话验收，覆盖普通对话、RAG 追问、最近知识片段复用和工具调用。
3. 设计绑定用户身份的 checkpoint 清理接口。
4. 在多标签页、自动重试或多实例部署前，为同一 `thread_id` 增加串行化或并发控制。

### 中期

1. 将用户偏好、部门信息等稳定事实写入长期 Store。
2. 设计 namespace，例如：

```text
(tenant_id, user_id, "preferences")
(tenant_id, user_id, "episodes")
(tenant_id, "policies")
```

3. 对长期记忆增加来源、更新时间、置信度和审计信息。
4. 区分只读组织规则与用户可修改偏好。

### 长期

1. 增加后台记忆整理任务。
2. 对 episodic memory 做去重、摘要和语义检索。
3. 将长期记忆访问纳入权限模型。
4. 建立用户查看、修正和删除记忆的能力。

## 12. 官方资料

- [LangGraph Persistence](https://docs.langchain.com/oss/python/langgraph/persistence)
- [LangGraph Memory](https://docs.langchain.com/oss/python/langgraph/add-memory)
- [Memory Overview](https://docs.langchain.com/oss/python/concepts/memory)
- [LangChain Long-term Memory](https://docs.langchain.com/oss/python/langchain/long-term-memory)
- [Checkpointer Integrations](https://docs.langchain.com/oss/python/integrations/checkpointers)
