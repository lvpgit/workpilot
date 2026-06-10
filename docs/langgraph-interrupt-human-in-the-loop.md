# LangGraph Interrupt 与 Human-in-the-Loop 学习笔记

本文是通用学习文档，用于理解 LangGraph `interrupt` / `resume` 和 LangChain Human-in-the-Loop 的关系、核心流程与实现要点。

参考官方文档：

- LangGraph interrupts: <https://docs.langchain.com/oss/python/langgraph/interrupts>
- LangGraph `Command(resume=...)`: <https://docs.langchain.com/oss/python/langgraph/graph-api>
- LangChain Human-in-the-Loop middleware: <https://docs.langchain.com/oss/python/langchain/human-in-the-loop>
- LangChain frontend Human-in-the-Loop pattern: <https://docs.langchain.com/oss/python/langchain/frontend/human-in-the-loop>

## 核心结论

`interrupt` 是 LangGraph 的底层暂停机制。暂停后必须使用 `Command(resume=...)` 恢复执行且需使用相同的 `thread_id`。

Human-in-the-Loop 是一种人工参与模式，通常依赖 LangGraph 的 `interrupt` 和 checkpointer 实现“暂停、保存状态、等待用户、恢复执行”。

可以简单理解为：

```text
interrupt/resume = 底层机制
Human-in-the-Loop = 基于这个机制做出来的人工审核/人工输入流程
```

LangChain 本身没有把 `interrupt` 当作普通 LangChain 工具函数来讲，而是在 Agent middleware 中提供了 Human-in-the-Loop 能力。这个 middleware 底层仍然依赖 LangGraph 的 interrupt 和持久化状态。

## 为什么需要 interrupt

普通 Agent 执行通常是一次性流程：

```text
用户输入
-> LLM 判断
-> 调用工具
-> 生成回答
-> 结束
```

但有些操作不能让 Agent 直接执行，例如：

```text
发送邮件
删除文件
执行 SQL
创建工单
修改订单状态
发起付款
调用运维脚本
```

这些操作需要人工确认。此时流程应该变成：

```text
用户输入
-> Agent 准备执行敏感操作
-> interrupt 暂停
-> 前端展示待确认内容
-> 用户批准 / 修改 / 拒绝
-> resume 恢复同一个 graph
-> graph 根据用户决定继续执行
```

这就是 Human-in-the-Loop。

## interrupt 做了什么

在 LangGraph 节点里调用：

```python
from langgraph.types import interrupt

def human_review_node(state):
    decision = interrupt({
        "action_type": "CREATE_TICKET",
        "payload": {
            "title": "支付失败",
            "priority": "HIGH",
        },
        "message": "是否确认创建该工单？",
    })

    return {"approval": decision}
```

执行到 `interrupt(...)` 时，LangGraph 会暂停当前 graph，并把传入的 payload 暴露给调用方。

这里要分清楚两个方向的数据：

```text
interrupt(payload)
  payload：从 graph 传出去，给前端展示“需要审核什么”

Command(resume=decision)
  decision：从前端传回来，作为 interrupt(...) 的返回值
```

也就是说，`interrupt` 第一次执行时不是普通函数返回，而是让 graph 暂停。等用户审核后再次恢复执行时，
`interrupt(...)` 这一行才会拿到 `resume` 传回来的人工审核结果。

调用方可以把这个 payload 交给前端展示：

```json
{
  "action_type": "CREATE_TICKET",
  "payload": {
    "title": "支付失败",
    "priority": "HIGH"
  },
  "message": "是否确认创建该工单？"
}
```

用户确认后，再用 `Command(resume=...)` 恢复执行：

```python
from langgraph.types import Command

graph.invoke(
    Command(resume={"approved": True}),
    config={"configurable": {"thread_id": "thread-1"}},
)
```

恢复后，`interrupt(...)` 这个函数调用会返回 `resume` 传入的值。

也就是说：

```python
decision = interrupt(...)
```

恢复后等价于：

```python
decision = {"approved": True}
```

## 机制分解

可以把 `interrupt/resume` 理解成一次“暂停并等待外部输入”的流程。

第一阶段，graph 暂停：

```text
节点执行到 interrupt(payload)
-> LangGraph 保存当前 thread 的 checkpoint
-> 当前 graph 本次执行停止
-> 调用方拿到 payload
-> 服务端把 payload 反馈给前端
```

其中 payload 是“需要审核的信息”，例如：

```json
{
  "actionType": "create_ticket",
  "message": "是否确认创建该工单？",
  "payload": {
    "title": "支付失败率升高",
    "priority": "HIGH"
  }
}
```

第二阶段，前端审核：

```text
前端展示确认卡片
-> 用户选择 approve / reject / edit
-> 前端把审核结果发回服务端
```

审核结果可以是：

```json
{
  "type": "edit",
  "payload": {
    "title": "支付失败率升高",
    "priority": "URGENT"
  }
}
```

第三阶段，graph 恢复：

```text
服务端调用 Command(resume=审核结果)
-> 使用同一个 thread_id 恢复同一个 graph
-> graph 从 checkpoint 继续
-> 执行到原来的 interrupt(...) 位置
-> interrupt(...) 返回 resume 传入的审核结果
-> 节点拿到人工审核结果
-> 后续 graph 继续执行
```

所以在节点代码里：

```python
decision = interrupt(payload)
```

恢复后，`decision` 就是前端传回来的审核结果。后续节点或当前节点后续逻辑就可以根据
`decision["type"]` 决定是执行、取消，还是使用编辑后的参数执行。

## GraphInterrupt 原理

`interrupt(...)` 看起来像一个普通函数调用，但它第一次执行时不是通过 `return` 返回。

在 LangGraph 运行时里，`interrupt(...)` 会抛出一个特殊的控制流异常：`GraphInterrupt`。LangGraph runtime 捕获到
这个异常后，会把它理解成“当前 graph 需要暂停”，而不是普通错误。

可以简化理解成：

```text
节点或工具执行到 interrupt(payload)
-> interrupt 抛出 GraphInterrupt
-> GraphInterrupt 携带 payload
-> LangGraph runtime 捕获 GraphInterrupt
-> 保存 checkpoint
-> 当前 graph 暂停
-> 调用方在 stream / invoke 结果中拿到 __interrupt__
```

所以 `GraphInterrupt` 不是业务异常，也不是工具执行失败。它更像是 LangGraph 内部使用的一种“暂停信号”。

这也是为什么不能随便用普通 `except Exception` 把它吞掉。如果业务代码捕获了 `GraphInterrupt` 并把它转换成普通错误，
LangGraph runtime 就收不到暂停信号，前端也就收不到 `human_interrupt`。

如果某个节点或工具执行器必须捕获普通工具异常，应单独放行 `GraphInterrupt`：

```python
from langgraph.errors import GraphInterrupt

try:
    result = selected_tool.invoke(arguments)
except GraphInterrupt:
    raise
except Exception as error:
    return {"error": type(error).__name__}
```

这个规则对“节点内 interrupt”和“工具内 interrupt”都一样。区别只是 `interrupt(...)` 写在哪里：

```text
节点内 interrupt：暂停信号从节点抛给 LangGraph runtime
工具内 interrupt：暂停信号从工具抛到工具执行器，再继续抛给 LangGraph runtime
```

工具内 interrupt 时，中间的工具执行器不能把 `GraphInterrupt` 当成普通工具失败处理。

## 流式与非流式反馈方式

不管是 `stream` 还是 `invoke`，`interrupt` 的核心机制都一样：graph 暂停，payload 需要反馈给前端，
前端审核后再用 `Command(resume=...)` 恢复。

区别只在于服务端如何拿到并反馈这个 payload。

### stream 方式

流式执行时，调用方可以在 stream 过程中检测到 interrupt 事件：

```text
graph.stream(...)
-> 普通 step / answer_delta 持续输出
-> 检测到 __interrupt__
-> 立即推送 human_interrupt SSE 给前端
-> 本次 stream 停止
```

这种方式适合实时产品体验：前端能看到执行步骤、回答增量，也能在 graph 暂停时立刻看到确认卡片。

WorkPilot 当前就是这种方式。

### invoke 方式

非流式执行时，`invoke` 不会边执行边推送。它会在本次调用结束时返回结果。

如果 graph 中途触发 interrupt，`invoke` 会提前返回包含 interrupt 信息的结果。服务端需要在
`invoke` 返回后检查是否包含 `__interrupt__`：

```text
graph.invoke(...)
-> 如果正常结束，返回最终 state / answer
-> 如果触发 interrupt，返回 interrupt payload
-> 服务端把 payload 作为普通 HTTP 响应返回前端
```

这种方式也能做人审，但体验是“一次请求返回后展示确认卡片”，没有中间步骤和回答流式输出。

如果 `invoke` 放在后台任务里，也可以这样处理：

```text
后台线程 graph.invoke(...)
-> 返回 interrupt payload
-> 后端把 run 状态改为 WAITING_FOR_HUMAN
-> 保存或推送 interrupt payload
-> 前端通过轮询或 SSE 得知需要确认
```

如果采用轮询，还需要把 interrupt payload 持久化到数据库，否则前端只能知道“等待确认”，不知道要确认什么。

## 最小流程

完整流程可以分成两次调用。

第一次调用：

```text
graph.invoke(input, config={"configurable": {"thread_id": "thread-1"}})
```

执行过程：

```text
START
-> 普通节点
-> human_review_node
-> interrupt(...)
-> graph 暂停
-> 返回 interrupt payload给前端
```

第二次调用：根据前端人工确认结果，恢复同一个graph的执行

```text
graph.invoke(Command(resume=human_decision), same_config)
```

执行过程：

```text
从 checkpoint 恢复
-> human_review_node 重新执行
-> interrupt(...) 返回 human_decision
-> 后续节点继续执行
-> END
```

重点是：恢复时必须使用同一个 `thread_id`。

## checkpointer 为什么必要

interrupt 不是简单的函数阻塞。

第一次请求结束后，服务端不能一直占着线程等用户确认。真实系统里用户可能几秒、几分钟甚至几小时后才确认。

所以 LangGraph 必须把当前 graph 状态保存到 checkpointer 中。

常见选择：

```text
开发测试：InMemorySaver
生产环境：Redis / Postgres / SQLite 等持久化 checkpointer
```

如果没有 checkpointer，graph 无法可靠保存“暂停在哪里、当前 state 是什么、thread_id 是什么”。

## resume 的关键点

恢复执行使用：调用interrupt的返回值就是 resume的值

```python
Command(resume=value)
```

`value` 可以是布尔值、字符串、对象、列表等。具体结构由你的 interrupt payload 和业务逻辑决定。

例如审批动作：

```json
{
  "approved": true
}
```

或者更完整：

```json
{
  "decision": "edit",
  "payload": {
    "title": "支付失败",
    "priority": "URGENT"
  }
}
```

恢复时必须使用同一个 config：

```python
config = {"configurable": {"thread_id": "thread-1"}}
```

否则 LangGraph 找不到之前暂停的 checkpoint。

## 节点会重新执行

这是最容易误解的点。

LangGraph resume 后，不是从 `interrupt(...)` 那一行的下一行继续执行。它会从该节点开头重新运行，然后在再次执行到同一个 `interrupt(...)` 时，用 resume 值替代 interrupt 返回值。

因此不要在 interrupt 前做不可重复的副作用。

不推荐：

```python
def node(state):
    create_ticket_in_database()  # 错：resume 后可能重复执行
    decision = interrupt("确认吗？")
    return {}
```

推荐：

```python
def node(state):
    decision = interrupt("确认吗？")
    if decision["approved"]:
        return {"approved": True}
    return {"approved": False}
```

真正写库动作应放在 interrupt 之后的节点，或者放在确认分支之后。

## interrupt 使用规则

官方文档中特别强调几个规则。

### 不要用 try/except 包住 interrupt

`interrupt` 通过特殊异常通知 LangGraph runtime 暂停执行。

如果你把它包在普通 `try/except` 里，可能会吞掉这个暂停信号。

不推荐：

```python
try:
    decision = interrupt("确认吗？")
except Exception:
    ...
```

如果外层确实需要捕获普通异常，例如工具执行器需要把普通工具失败转换为可读错误，也要先放行 `GraphInterrupt`：

```python
try:
    result = run_tool()
except GraphInterrupt:
    raise
except Exception:
    return {"error": "tool_failed"}
```

### 不要随意改变 interrupt 调用顺序

同一个节点中可以有多个 interrupt，但恢复值是按 interrupt 调用顺序匹配的。

如果第一次运行顺序是：

```text
interrupt A
interrupt B
interrupt C
```

恢复时也必须保持这个顺序。

不要根据非确定性条件跳过某个 interrupt，否则 resume 值可能对应错。

### interrupt 前避免副作用

因为节点会重新执行，interrupt 前的代码可能执行多次。

安全做法：

```text
准备展示 payload 可以放在 interrupt 前
真实写操作放在 interrupt 后，且必须根据 resume 决策执行
```

## Human-in-the-Loop 的几种决策

LangChain Human-in-the-Loop middleware 通常把人工决策分成几类：

```text
approve：批准，按原工具参数执行
edit：修改工具参数后执行
reject：拒绝执行，并把拒绝原因反馈给 Agent
respond：跳过工具执行，把人工回复作为工具结果
```

这些决策适合审查工具调用。

例如 Agent 想调用：

```json
{
  "name": "send_email",
  "args": {
    "to": "user@example.com",
    "subject": "通知",
    "body": "..."
  }
}
```

人工可以：

```text
approve：直接发送
edit：修改收件人或正文后发送
reject：拒绝发送，并说明原因
respond：不执行工具，而是给 Agent 一个替代回复
```

## LangGraph interrupt 与 LangChain HITL middleware 的区别

### LangGraph interrupt

这是底层机制，适合你自己写 graph 节点。

特点：

```text
更灵活
可以中断任意节点
可以自定义 payload
可以做复杂审批、表单补充、多步人工输入
需要自己设计前端、resume 接口和状态流转
```

适合：

```text
学习 interrupt/resume
自定义业务审批
复杂流程编排
需要精确控制暂停点
```

### LangChain HumanInTheLoopMiddleware

这是更上层的 Agent middleware，主要用于审查工具调用。

特点：

```text
围绕工具调用自动触发人工审核
可以配置哪些工具需要审核
内置 approve/edit/reject/respond 决策类型
依赖 LangGraph checkpointer 和 interrupt
更适合 create_agent 风格的 Agent
```

适合：

```text
已经用 create_agent
主要想审核敏感工具调用
不想手写太多 graph 节点
```

## human-in-the-loop 是否依赖 interrupt

在 LangGraph / LangChain 当前体系里，可以这样理解：

```text
LangGraph human-in-the-loop 基本依赖 interrupt + checkpointer。
LangChain HumanInTheLoopMiddleware 也是通过触发 interrupt 来暂停 Agent。
```

但“human-in-the-loop”这个词本身是更广义的产品模式。

广义上，也可以不用 LangGraph interrupt，例如：

```text
Agent 生成提议
-> 本轮结束
-> 前端确认
-> 后端独立执行
```

这也是人工确认，但不是 LangGraph interrupt/resume。

两种方式的区别：

| 模式 | Agent 是否暂停 | 是否 resume 同一个 graph | 复杂度 | 适合场景 |
|---|---|---|---|---|
| 提议后结束 | 否 | 否 | 低 | 简单确认，例如创建工单 |
| interrupt/resume | 是 | 是 | 中高 | 学习 LangGraph、复杂多步任务、确认后继续推理 |

如果目标是学习 LangGraph，那么应该做 interrupt/resume。

## 通用架构流程

一个典型前后端流程：

```text
1. 前端发起 Agent 请求
2. 后端/ai-service 调用 graph
3. graph 执行到 human_review_node
4. human_review_node 调用 interrupt(payload)
5. graph 暂停，checkpoint 保存状态
6. 服务端把 interrupt payload 返回给前端
7. 前端显示确认卡片
8. 用户选择 approve/edit/reject/respond
9. 前端调用 resume 接口
10. 服务端用同一个 thread_id 调用 graph.invoke(Command(resume=decision), config)
11. graph 从 checkpoint 恢复
12. interrupt(...) 返回 decision
13. graph 继续执行后续节点
14. 最终完成并返回结果
```

## 写操作确认的推荐节点形态

可以拆成两个节点。

第一个节点只负责人审：

```python
def human_approval_node(state):
    decision = interrupt({
        "action_type": "CREATE_TICKET",
        "payload": state["proposed_action"],
        "allowed_decisions": ["approve", "edit", "reject"],
    })
    return {"human_decision": decision}
```

第二个节点根据结果执行：

```python
def execute_approved_action_node(state):
    decision = state["human_decision"]
    if decision["type"] == "reject":
        return {"answer": "已取消创建工单。"}

    payload = state["proposed_action"]
    if decision["type"] == "edit":
        payload = decision["payload"]

    # 这里才执行真实写操作
    ticket = create_ticket(payload)
    return {"answer": f"已创建工单：{ticket['id']}"}
```

这样可以避免在 interrupt 前做副作用。

## 与 streaming 的关系

流式执行时，graph 可能一边输出模型 token 或节点 update，一边遇到 interrupt。

通用处理方式：

```text
stream 输出普通事件
-> 检测到 interrupt
-> 发送 interrupted 事件给前端
-> 当前 run 进入 WAITING_CONFIRMATION / INTERRUPTED 状态
-> 用户确认后 反馈resume
-> 继续 stream 后续事件（从 interrupt 节点恢复同一个graph的执行）
```

前端需要把 interrupt payload 渲染为确认卡片。

## WorkPilot 当前实现

WorkPilot 已经按 LangGraph `interrupt/resume` 实现了人工确认写操作。当前有两个样例：

```text
create_ticket：节点级 interrupt，在 human_approval_node 暂停，在 execute_approved_action_node 执行
update_ticket_status：工具内部 interrupt，在工具函数内暂停，resume 后仍由工具函数继续决定是否执行
```

### create_ticket 链路

`create_ticket` 当前链路：

```text
前端 POST /api/agent/runs
-> backend 后台线程调用 ai-service /agent/chat/stream
-> LangGraph call_llm_node 生成 create_ticket tool_call
-> route_after_llm 进入 human_approval_node
-> human_approval_node 调用 interrupt(payload)
-> ai-service stream 检测到 __interrupt__，输出 human_interrupt SSE
-> backend 透传 human_interrupt，run 状态置为 WAITING_FOR_HUMAN
-> 前端展示确认卡片
-> 用户 approve / reject / edit
-> 前端 POST /api/agent/runs/{runId}/resume
-> backend 调用 ai-service /agent/chat/resume/stream
-> ai-service 使用 Command(resume=decision) 恢复同一个 thread_id
-> human_approval_node 中的 interrupt(...) 返回 decision
-> execute_approved_action_node 根据 decision 执行或取消 create_ticket
-> call_llm_node 基于 ToolMessage 生成最终回答
-> completed 返回前端并落库 agent_runs
```

### update_ticket_status 链路

`update_ticket_status` 用于修改工单状态，采用工具内部 `interrupt(...)`：

```text
前端 POST /api/agent/runs
-> backend 后台线程调用 ai-service /agent/chat/stream
-> LangGraph call_llm_node 生成 update_ticket_status tool_call
-> route_after_llm 进入 execute_tools_node
-> execute_tools_node 调用 tool_executor
-> update_ticket_status 工具函数内部调用 interrupt(payload)
-> interrupt 抛出 GraphInterrupt
-> execute_tools_node 放行 GraphInterrupt
-> ai-service stream 检测到 __interrupt__，输出 human_interrupt SSE
-> 前端展示确认卡片
-> 用户 approve / reject / edit
-> 前端 POST /api/agent/runs/{runId}/resume
-> ai-service 使用 Command(resume=decision) 恢复同一个 thread_id
-> update_ticket_status 再次执行到 interrupt(...) 时拿到 decision
-> approve / edit 时调用 backend PATCH /internal/agent-tools/tickets/{id}/status
-> 工具结果写入 ToolMessage
-> call_llm_node 基于 ToolMessage 生成最终回答
```

这个样例说明：`interrupt` 不一定只能写在节点里，也可以写在工具内部。关键是中间层不能吞掉
`GraphInterrupt`，否则 LangGraph runtime 收不到暂停信号。

当前关键文件：

```text
ai-service/app/tools/request_create_ticket.py
ai-service/app/tools/update_ticket_status.py
ai-service/app/agent/nodes.py
ai-service/app/agent/workflow.py
ai-service/app/main.py
backend/src/main/java/com/workpilot/controller/InternalAgentToolController.java
backend/src/main/java/com/workpilot/service/impl/AgentClient.java
backend/src/main/java/com/workpilot/service/impl/AgentRunService.java
backend/src/main/java/com/workpilot/controller/AgentRunController.java
web/src/App.vue
web/src/api.ts
```

### ai-service

- `create_ticket` 是敏感写工具，会调用 backend 内部接口创建真实工单。
- `update_ticket_status` 是工单状态更新工具，会在工具内部触发 `interrupt(...)`，人工确认后调用 backend 内部接口修改状态。
- `human_approval_node` 只负责构造确认 payload 并调用 `interrupt(...)`。
- `execute_approved_action_node` 只在 resume 后执行真实写操作。
- `HUMAN_APPROVAL_TOOL_CONFIGS` 是敏感工具注册表，后续新增需要人工确认的写工具时优先扩展这里。
- `execute_tools_node` 必须放行 `GraphInterrupt`，支持工具内部 `interrupt` 正常暂停 graph。
- `/agent/chat/resume/stream` 接收：

```json
{
  "conversation_id": "conversation-xxx",
  "resume": {
    "type": "approve"
  }
}
```

其中 `resume.type` 当前支持：

```text
approve：按原 payload 执行
reject：取消执行，把取消结果作为 ToolMessage 交回 LLM
edit：用用户编辑后的 payload 覆盖原 payload 后执行
```

### backend

- backend 仍然是前端和 ai-service 之间的代理，不让前端直接访问 ai-service。
- `AgentClient.streamChat(...)` 调用 `/agent/chat/stream`。
- `AgentClient.streamResume(...)` 调用 `/agent/chat/resume/stream`。
- `AgentRunService` 收到 `human_interrupt` 后会把 run 标记为 `WAITING_FOR_HUMAN`。
- `POST /api/agent/runs/{runId}/resume` 会刷新 SSE token，清理旧事件缓存，并启动新的后台恢复任务。
- `AgentRunEventHub.reset(runId)` 用于 resume 前丢弃旧的 `human_interrupt` 缓存，避免前端重新订阅时看到旧确认事件。

### 前端

- 前端监听 `human_interrupt` SSE 事件。
- 收到事件后展示人工确认卡片，包含 action、payload、toolCallId、interruptId。
- 用户可以直接确认、拒绝，或编辑 JSON 后确认。
- 点击后前端调用 `POST /api/agent/runs/{runId}/resume`，拿到新的 `sseToken` 后继续订阅 `/events`。

### 锁与状态语义

`human_interrupt` 后，后端后台线程会结束并释放会话运行锁。这是合理的，因为不能让线程和运行锁一直等用户操作。

但业务上该会话仍然有一个未完成的 run。因此 WorkPilot 使用 `WAITING_FOR_HUMAN` 作为业务占用状态：

```text
短时运行锁：保护正在执行或正在 resume 的瞬间并发
WAITING_FOR_HUMAN：保护等待人工确认期间的 checkpoint，不允许同一会话提交新 run
```

也就是说，同一会话存在 `WAITING_FOR_HUMAN` run 时，新的 `POST /api/agent/runs` 会返回 `409 CONFLICT`，
提示先处理待确认操作。`POST /api/agent/runs/{runId}/resume` 则会重新抢占运行锁并恢复执行。

### 当前联调结果

用户已完成真实前后端联调：

```text
approve：Agent 恢复执行并创建工单
reject：Agent 恢复执行但取消创建工单
edit：Agent 使用编辑后的 payload 恢复执行并创建工单
update_ticket_status：已接入工具内部 interrupt 链路，后续继续回归确认状态流转、拒绝和编辑分支
```

三类操作均能继续返回最终回答。

## 常见坑

### 没有 checkpointer

没有 checkpointer 就无法可靠 resume。

### resume 时 thread_id 不一致

resume 必须使用同一个 `thread_id`。

### 在 interrupt 前写库

节点恢复会重新执行，可能重复写库。

### 把 interrupt 当成普通 return

interrupt 是暂停机制，不是普通返回值。第一次运行时它会暂停 graph；恢复后它才会变成 resume 传入的值。

### 对简单确认过早使用 interrupt

如果只是“Agent 提议，用户确认，后端执行”，不一定需要 interrupt/resume。

如果目标是学习 LangGraph 或做复杂任务，interrupt/resume 更有价值。

## 总结

`interrupt` 是 LangGraph 的暂停点。

`Command(resume=...)` 是恢复暂停 graph 的方式。

`thread_id` 和 checkpointer 是恢复同一个 graph 的关键。

Human-in-the-Loop 是基于 interrupt/resume 做出来的人工参与流程。

LangChain 的 HumanInTheLoopMiddleware 是更高层封装，适合审核 agent 工具调用；手写 LangGraph interrupt 节点则更适合学习和自定义复杂业务流程。
