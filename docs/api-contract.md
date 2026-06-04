# 接口约定

## OpenAPI

后端启动后可以访问：

```text
Swagger UI: http://localhost:8080/api/swagger-ui/index.html
OpenAPI JSON: http://localhost:8080/api/v3/api-docs
```

## Spring Boot backend

### 登录

`POST /api/auth/login`

```json
{
  "username": "admin",
  "password": "admin123"
}
```

返回：

```json
{
  "sessionId": "7c0f3c0e-xxxx-xxxx-xxxx-xxxxxxxxxxxx",
  "username": "admin",
  "displayName": "System Admin",
  "roleCode": "ADMIN"
}
```

登录后前端请求会携带：

```http
X-Session-Id: 7c0f3c0e-xxxx-xxxx-xxxx-xxxxxxxxxxxx
```

### 健康检查

`GET /api/health`

### Agent 对话

`POST /api/agent/conversations`

创建当前登录用户的 Agent 会话。该接口需要携带 `X-Session-Id`，仅 `ADMIN` / `OPERATOR` 可用。

返回：

```json
{
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "title": null,
  "status": "ACTIVE",
  "createdAt": "2026-06-04T15:41:00",
  "updatedAt": "2026-06-04T15:41:00",
  "lastActiveAt": "2026-06-04T15:41:00"
}
```

`GET /api/agent/conversations`

查询当前登录用户的 ACTIVE Agent 会话列表，不会返回其他用户的会话，也不会暴露 `ownerUsername`。

`DELETE /api/agent/conversations/{conversationId}`

删除当前登录用户的 Agent 会话。后端会先校验会话归属，再将业务会话软删除，并调用 ai-service 清理对应
LangGraph checkpoint。checkpoint 清理失败不会回滚业务会话删除。

如果该会话正在运行 Agent 请求且运行锁未过期，接口会返回 `409 CONFLICT`，避免运行中的请求继续写入已删除
会话的 checkpoint。

当前联调结论：前端只使用后端创建和返回的 `conversationId`；创建/选择会话后调用 `POST /api/agent/chat`
可以通过归属校验；删除当前会话后，前端会刷新列表并切换到剩余会话，或在没有剩余会话时自动创建新会话。

返回：

```json
{
  "deleted": true
}
```

`POST /api/agent/chat`

```json
{
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "message": "订单支付失败率升高，帮我排查"
}
```

`conversationId` 必须先通过 `POST /api/agent/conversations` 创建，并且归属于当前登录用户。
后端调用 ai-service 前会校验会话归属；越权、已删除或不存在的会话不会继续调用 ai-service。
同一 `conversationId` 同一时间只允许一个 Agent 请求运行；如果已有请求正在处理，后端会返回
`409 CONFLICT`，提示当前会话正在处理中。

返回中的 `citations` 会优先使用知识库检索命中结果：

```text
knowledge://document/1/chunk/10 score=0.9100
```

返回中的 `steps` 会包含检索观测字段，便于调试是否发生检索或最近知识片段复用：

```json
{
  "steps": [
    "识别用户意图",
    "retrieval_route=search",
    "retrieval_reason=问题涉及企业内部排障流程",
    "retrieval_query=订单支付失败率升高如何排查",
    "基于知识片段或工具结果生成回答",
    "判断是否需要人工介入"
  ]
}
```

后端调用 ai-service 时只转发会话 ID 和用户消息。问答阶段的 RAG 检索固定由 ai-service 完成：

```json
{
  "conversation_id": "conv-001",
  "message": "订单支付失败率升高，帮我排查"
}
```

### 工单

`GET /api/tickets`

`POST /api/tickets`

```json
{
  "title": "支付失败率升高",
  "description": "Agent 初步判断需要人工介入",
  "priority": "HIGH"
}
```

`PATCH /api/tickets/{id}/status`

```json
{
  "status": "IN_PROGRESS"
}
```

合法状态流转：

```text
OPEN -> IN_PROGRESS / CLOSED
IN_PROGRESS -> RESOLVED / OPEN
RESOLVED -> CLOSED / IN_PROGRESS
CLOSED -> 不可再流转
```

### 知识库

`GET /api/knowledge/documents`

返回字段包含：

```json
[
  {
    "id": 1,
    "title": "支付系统排障手册",
    "category": "SRE",
    "contentType": "MARKDOWN",
    "status": "INDEXED",
    "objectKey": "knowledge/2026-05-28/uuid-runbook.md",
    "fileName": "runbook.md",
    "fileSize": 1024
  }
]
```

`POST /api/knowledge/documents`

```json
{
  "title": "支付系统排障手册",
  "category": "SRE",
  "contentType": "MARKDOWN"
}
```

`POST /api/knowledge/documents/upload`

请求类型：`multipart/form-data`

字段：

```text
title: 文档标题
category: 文档分类
file: .txt 或 .md 文件，最大 5MB
```

处理结果：

```text
原始文件 -> MinIO bucket workpilot-knowledge
文件元数据 -> knowledge_documents
解析文本 -> knowledge_documents.content_text
文本切分 -> knowledge_chunks
embedding -> Qdrant
状态 -> INDEXED
```

`POST /api/knowledge/search`

用于调试知识库向量检索链路。

```json
{
  "query": "支付失败怎么排查？",
  "limit": 5
}
```

`limit` 可选，默认 5，最大 20。

返回字段包含：

```json
[
  {
    "documentId": 1,
    "chunkId": 10,
    "chunkIndex": 0,
    "content": "支付失败排查步骤...",
    "charCount": 128,
    "score": 0.91
  }
]
```

### 审计日志

`GET /api/audit/logs?limit=50`

返回最近操作日志，`limit` 默认 50，后端会限制在 1 到 100 之间。

当前记录的动作：

```text
Agent 对话
工单创建
工单状态更新
知识文档创建
知识文档上传
知识文档分片
```

## FastAPI ai-service

### Agent 工作流

`POST /agent/chat`

```json
{
  "conversation_id": "conv-001",
  "message": "订单支付失败率升高，帮我排查"
}
```

`conversation_id` 会映射为 LangGraph `thread_id`。当 AI Service 使用 Redis checkpointer 时，
相同 ID 会在调用 Graph 前自动恢复此前 checkpoint；不同 ID 的短期记忆相互隔离。

`DELETE /agent/checkpoints/{conversation_id}`

删除指定会话对应的 LangGraph checkpoint thread。该接口用于 backend 删除业务会话后清理 ai-service
短期记忆，不直接提供给前端调用。

当前联调结论：backend 删除业务会话后会调用该接口清理对应 checkpoint；清理失败只影响短期记忆释放，
不会回滚业务会话软删除。

返回：

```json
{
  "conversation_id": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "deleted": true
}
```

### 健康检查

`GET /health`

返回字段包括：

```json
{
  "status": "ok",
  "checkpointerProvider": "redis",
  "checkpointerReady": true,
  "checkpointTtlMinutes": 10080,
  "checkpointRefreshOnRead": true
}
```

健康检查不会暴露 Redis URL、密码或 LLM API key。
