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
  "username": "admin",
  "displayName": "System Admin",
  "roleCode": "ADMIN"
}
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

`POST /api/knowledge/documents`

```json
{
  "title": "支付系统排障手册",
  "category": "SRE",
  "contentType": "MARKDOWN"
}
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
