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

`POST /api/agent/chat`

```json
{
  "conversationId": "conv-001",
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
    "status": "PARSED",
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
状态 -> PARSED
```

### 审计日志

`GET /api/audit/logs?limit=50`

返回最近操作日志，`limit` 默认 50，后端会限制在 1 到 100 之间。

当前记录的动作：

```text
AGENT_CHAT
TICKET_CREATED
TICKET_STATUS_UPDATED
KNOWLEDGE_DOCUMENT_CREATED
KNOWLEDGE_DOCUMENT_UPLOADED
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
