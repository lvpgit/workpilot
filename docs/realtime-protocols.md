# 实时通信协议：Polling、SSE 与 WebSocket

本文记录 WorkPilot 后续实现 Agent 实时执行过程、回答流式输出时需要理解的通信方案。
后续如果继续学习或接入实时协议相关能力，都可以追加到本文。

## 1. 先理解普通 HTTP

最常见的 HTTP API 是一次请求对应一次响应：

```text
Browser -> POST /api/agent/chat
Backend -> 等 Agent 完整执行完
Backend -> 返回完整 answer
```

这种方式简单，但不适合长耗时 Agent：

- 前端只能等最终结果，中间没有反馈。
- 后端请求线程会一直被占用。
- 如果 LLM、检索、工具调用很慢，用户会觉得页面卡住。
- 请求超时后，前端可能不知道后台到底有没有完成。

所以当我们想让前端看到“正在检索、正在调用工具、正在生成回答”时，就需要实时或准实时通信。

## 2. Polling：轮询

轮询是前端定时请求后端，查任务记录表，问任务是否完成。

```text
POST /api/agent/runs
-> 返回 runId

GET /api/agent/runs/{runId} #查表看当前agent请求状态是否变更为已完成
-> PENDING

1.5 秒后再 GET
-> RUNNING

再 GET
-> COMPLETED + answer
```

### 优点

- 实现简单。
- 后端不用维护长连接。
- 兼容性最好，代理、网关、浏览器一般都支持。
- 非常适合“查结果好了没”。

### 缺点

- 不是实时，有轮询间隔延迟。
- 请求数量会变多。
- 如果想展示很多细粒度步骤，需要后端频繁落库或写缓存，前端再轮询读取。

### 适合场景

- 任务状态查询。
- 文件处理、离线任务、报表生成。
- 只需要展示 `PENDING / RUNNING / COMPLETED / FAILED`。
- 对实时性要求不高。

## 3. Long Polling：长轮询

长轮询是普通轮询的改进版。

前端发起请求后，如果后端暂时没有新事件，不立刻返回，而是等到有事件或超时再返回。

```text
GET /events?runId=123
-> 后端等一会儿
-> 有新事件时返回
-> 前端马上再发下一次 GET
```

它比普通轮询更实时，但仍然是“一次响应结束后，再发下一次请求”。

WorkPilot 当前不优先考虑长轮询，因为 SSE 可以更自然地表达持续事件流。

## 4. SSE：Server-Sent Events

SSE 是服务端向浏览器持续推送事件的协议。

浏览器打开一个 HTTP 连接，后端不立刻结束响应，而是持续写入事件：

```text
Browser -> GET /events
Backend -> event: progress
           data: {"percent":10,"message":"任务已开始"}

Backend -> event: message
           data: {"text":"有一条新的系统通知"}

Backend -> event: done
           data: {"status":"COMPLETED"}
```

前端用 `EventSource` 接收：

```ts
const source = new EventSource("/events")

source.addEventListener("progress", (event) => {
  const payload = JSON.parse(event.data)
  console.log(payload.percent, payload.message)
})

source.addEventListener("message", (event) => {
  const payload = JSON.parse(event.data)
  console.log(payload.text)
})
```

### 4.1 SSE 的响应格式

SSE 使用普通 HTTP 响应，但 `Content-Type` 是：

```text
text/event-stream
```

每个事件是文本格式：

```text
event: progress
data: {"percent":10,"message":"任务已开始"}

event: message
data: {"text":"有一条新的系统通知"}

event: done
data: {"status":"COMPLETED"}

```

注意每个事件之间有一个空行。

常用字段：

```text
event: 事件类型
data: 事件数据
id: 事件 ID，可用于断线恢复
retry: 浏览器重连间隔，单位毫秒
```

如果不写 `event`，前端会收到默认的 `message` 事件。

### 4.2 SSE 的通用使用方式

SSE 的使用可以分成三步：

```text
1. 前端发起一个 GET 请求，打开 SSE 连接。
2. 服务端保持 HTTP 响应不关闭，持续写入 SSE 格式文本。
3. 前端用 EventSource 监听不同事件类型，并读取 event.data。
```

服务端推送一条消息时，本质上就是向响应流写入一段文本：

```text
event: progress
data: {"percent":30,"message":"处理中"}

```

推送多条消息时，继续向同一个响应流写入即可：

```text
event: progress
data: {"percent":30,"message":"处理中"}

event: progress
data: {"percent":60,"message":"即将完成"}

event: done
data: {"status":"COMPLETED"}

```

前端监听方式：

```ts
const source = new EventSource("/events")

source.addEventListener("progress", (event) => {
  const payload = JSON.parse(event.data)
  console.log("progress", payload.percent)
})

source.addEventListener("done", (event) => {
  const payload = JSON.parse(event.data)
  console.log("done", payload.status)
  source.close()
})

source.onerror = () => {
  console.log("SSE connection error")
}
```

如果服务端不写 `event` 字段，前端就监听默认的 `message` 事件：

```text
data: {"text":"默认消息"}

```

```ts
source.onmessage = (event) => {
  const payload = JSON.parse(event.data)
  console.log(payload.text)
}
```

服务端一般还会设置这些响应头：

```http
Content-Type: text/event-stream
Cache-Control: no-cache
Connection: keep-alive
```

不同语言和框架写法不同，但核心动作相同：设置 `text/event-stream`，保持连接，持续 `write` 或 `yield`
符合 SSE 格式的文本块。

### 4.3 SSE 的连接特点

SSE 是单向的：

```text
Backend -> Browser
```

前端不能通过同一条 SSE 连接向后端发消息。如果前端要发新指令，需要再走普通 HTTP API，例如：

```text
POST /tasks
POST /tasks/{taskId}/cancel
```

SSE 本质上还是 HTTP 连接，只是这个响应会持续打开。

### 4.4 EventSource 的自动重连

浏览器原生 `EventSource` 有自动重连能力。

如果连接断开，浏览器会尝试重新连接。服务端如果发送了事件 `id`，浏览器重连时会携带 `Last-Event-ID`，后端可以用它补发丢失事件。

第一版可以不做完整补发机制，但要知道：

- 自动重连是 SSE 的优势。
- 如果要严格不丢事件，需要服务端保存事件日志。
- 如果不保存事件日志，断线后可以让前端调用 `GET /runs/{runId}` 查询最终状态兜底。

### 4.5 EventSource 的限制

浏览器原生 `EventSource` 主要限制：

- 只支持 `GET`。
- 不能像 `fetch` 那样方便地设置自定义请求头。
- 不适合上传请求体。
- 主要适合服务端向前端推送。

如果系统认证依赖自定义请求头，直接使用原生 `EventSource` 时需要额外处理认证问题：

1. 改为 HttpOnly Cookie 会话，`EventSource` 自动携带 Cookie。
2. 或在 SSE URL 上携带一次性订阅 token。
3. 或不用原生 `EventSource`，改用 `fetch` 读取 stream，这样可以带 header。

使用一次性订阅 token 时，常见流程是：

```text
POST /tasks
-> 正常携带登录态或自定义认证 header
-> 后端创建任务，并返回 taskId 和 sseToken

GET /tasks/{taskId}/events?token=...
-> SSE 订阅事件
```

`sseToken` 应该短期有效，并绑定任务、用户和权限范围。

### 4.6 SSE 的部署注意点

SSE 需要代理和网关支持流式响应。

常见注意事项：

- 不要让 Nginx 缓冲 SSE 响应。
- 保持连接不要被过早超时关闭。
- 后端定期发送 heartbeat，避免中间代理认为连接空闲。
- 响应头通常需要 `Cache-Control: no-cache`。
- 每个打开的 SSE 连接都会占用一定服务端资源。

心跳可以是注释事件：

```text
: ping

```

## 5. WebSocket

WebSocket 是浏览器和服务端之间的双向长连接。

建立连接后，双方都可以主动发消息：

```text
Browser <-> Backend
```

适合高频双向通信。

### 优点

- 双向实时。
- 一个连接可以承载多个消息类型。
- 前端可以在同一条连接上发送取消、暂停、继续、补充指令。
- 适合复杂实时交互。

### 缺点

- 比 SSE 复杂。
- 要设计连接管理、鉴权、心跳、重连、消息序号。
- 部署时需要确认代理支持 WebSocket upgrade。
- 对普通 Agent 输出流来说通常偏重。

### 适合场景

- 实时协作。
- 在线游戏。
- 语音、实时控制。
- 多人共享状态。
- 前端和后端都需要频繁主动发消息。

## 6. fetch ReadableStream

除了 `EventSource`，前端也可以用 `fetch` 读取流式响应。

优点：

- 支持 `POST`。
- 可以带自定义 header，比如 `X-Session-Id`。
- 可以直接发 body。

缺点：

- 前端要自己解析流。
- 没有 `EventSource` 那么简单的事件模型。
- 自动重连需要自己实现。

适合直接做：

```text
POST /api/agent/chat/stream
```

如果 WorkPilot 想保留 `X-Session-Id` header，又不想引入 SSE token，`fetch stream` 是一个可选方案。

## 7. 对比总结

| 方案 | 方向 | 是否长连接 | 前端复杂度 | 后端复杂度 | 适合用途 |
|---|---|---:|---:|---:|---|
| 普通 HTTP | 请求 -> 响应 | 否 | 低 | 低 | 快速接口、短任务 |
| 轮询 | 前端反复查询 | 否 | 低 | 低 | 查任务状态 |
| 长轮询 | 前端等待一次新事件 | 近似长连接 | 中 | 中 | 简单实时通知 |
| SSE | 服务端 -> 前端 | 是 | 中 | 中 | Agent 步骤、文本流、通知 |
| fetch stream | 服务端 -> 前端 | 是 | 中高 | 中 | POST 流式响应、可带 header |
| WebSocket | 双向 | 是 | 高 | 高 | 双向实时协作、高频交互 |

## 8. WorkPilot 当前实现

WorkPilot 最终目标是：

- 前端实时看到 Agent 执行过程。
- 前端看到最终回答的流式输出。
- 仍然保留 run 记录、会话归属校验和运行锁。

推荐路线：

```text
POST /api/agent/runs
-> 创建 run，校验权限，抢运行锁，启动后台任务
-> 返回 runId

GET /api/agent/runs/{runId}/events
-> SSE 推送执行事件和 answer delta

GET /api/agent/runs/{runId}
-> 查询最终状态，作为 SSE 断线兜底
```

当前已经完成：

```text
run_started
run_status
step
answer_delta
completed
failed
heartbeat
```

当前链路：

```text
web
-> POST /api/agent/runs 创建 run
-> EventSource 订阅 /api/agent/runs/{runId}/events?token=...
-> 监听 step 展示执行过程
-> 监听 answer_delta 平滑追加回答
-> 监听 completed 修正最终完整结果

backend
-> 后台线程执行 Agent run
-> AgentRunEventHub 转发 run_status / step / answer_delta / completed / failed
-> run 结束后写入 agent_runs，供刷新和断线兜底

ai-service
-> /agent/chat/stream
-> LangGraph stream_mode=["updates", "custom"]
-> call_llm_node 内部调用 ChatModel.stream(...)
-> get_stream_writer() 写出 answer_delta
```

这样做的原因：

- 执行事件主要由我们自己的节点代码产生，可控、可脱敏。
- `answer_delta` 只从最终回答节点产生，不把检索路由、追问改写、摘要等内部 LLM 输出暴露给前端。
- 保留 `GET /runs/{runId}` 可以让前端在 SSE 断开时恢复最终结果。
- 保留 `completed` 完整结果可以修正前端实时增量显示中的丢包、断线或重复问题。

### 8.1 前端流式显示为什么需要缓冲

SSE 是实时推送，但不保证每次到达的文本大小均匀。LLM provider、LangChain、FastAPI、backend
代理和浏览器网络栈都可能把多个 token 合并成一个 chunk。

如果前端收到 `answer_delta` 就立刻整段追加，视觉上会像“一段一段跳出来”。WorkPilot 当前做法是：

```text
answer_delta 到达
-> 放入前端 buffer
-> 用短定时器每次吐出少量字符
-> buffer 堆积时自适应加快
-> completed 到达后用完整 answer 修正最终结果
```

这个缓冲层只改变显示节奏，不改变协议语义；真实的最终答案仍以后端 `completed` 和
`GET /api/agent/runs/{runId}` 返回的完整结果为准。

## 9. “思考过程”和“执行过程”的边界

前端应该展示 Agent 的可观测执行过程，而不是模型隐藏推理链。

可以展示：

```text
正在判断是否需要检索知识库
已决定检索知识库
正在改写追问
正在检索知识库
找到 3 条相关片段
正在调用工具 get_current_time
正在生成回答
```

不应该展示：

```text
模型内部逐字推理、自我辩论、隐藏 chain-of-thought
```

原因：

- 原始推理链可能不稳定、冗长且误导用户。
- 很多模型和平台不会提供隐藏推理内容。
- 产品上更有价值的是清晰、可验证的执行轨迹。

所以 WorkPilot 应该展示“Agent 做了什么、用了哪些资料、调用了什么工具、得到什么结果”，而不是展示模型内部独白。

## 10. 后续追加区

后续可以继续补充：

- Spring Boot 中 `SseEmitter` / `Flux<ServerSentEvent<?>>` 的实现差异。
- FastAPI 中 StreamingResponse / SSE 的实现方式。
- LangGraph streaming event 如何映射为前端事件。
- SSE token 鉴权设计。
- Nginx / 网关对 SSE 的配置。
- SSE 断线重连和事件补发策略。
- WebSocket 在 Agent 取消、暂停、继续中的适用性。
