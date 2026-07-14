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

`GET /api/agent/conversations/{conversationId}/runs?limit=50`

查询当前登录用户在指定 Agent 会话下的历史 run 记录。后端会先校验会话归属，只返回当前用户自己的
`agent_runs`。`limit` 可选，默认 50，服务端会限制最大值。返回结果按创建时间正序排列，前端可以直接渲染为历史对话。历史 run 会携带 `attachments` 元数据，前端据此展示图片附件、PDF/DOCX 预览入口或下载兜底。

返回：

```json
[
  {
    "runId": 123,
    "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
    "userMessage": "订单支付失败率升高，帮我排查",
    "status": "COMPLETED",
    "answer": "支付失败率升高可能与网关超时、风控拦截或下游渠道异常有关...",
    "steps": ["识别用户意图", "检索知识库", "生成回答"],
    "citations": ["knowledge://document/1/chunk/10?score=0.9100"],
    "attachments": [
      {
        "fileName": "screen.png",
        "contentType": "image/png",
        "modality": "image",
        "objectKey": "agent-attachments/2026-07-09/...",
        "fileSize": 102400,
        "charCount": 18,
        "truncated": false,
        "status": "image_ocr_ready",
        "errorMessage": "",
        "derivedAttachments": []
      }
    ],
    "ticketSuggested": true,
    "errorMessage": null,
    "createdAt": "2026-06-06T15:00:00",
    "startedAt": "2026-06-06T15:00:01",
    "finishedAt": "2026-06-06T15:00:08",
    "updatedAt": "2026-06-06T15:00:08"
  }
]
```

`DELETE /api/agent/conversations/{conversationId}`

删除当前登录用户的 Agent 会话。后端会先校验会话归属，再将业务会话软删除，并调用 ai-service 清理对应
LangGraph checkpoint。checkpoint 清理失败不会回滚业务会话删除。

如果该会话正在运行 Agent 请求且运行锁未过期，接口会返回 `409 CONFLICT`，避免运行中的请求继续写入已删除
会话的 checkpoint。

当前联调结论：前端只使用后端创建和返回的 `conversationId`；创建/选择会话后调用 Agent run 接口可以通过归属校验；删除当前会话后，前端会刷新列表并切换到剩余会话，或在没有剩余会话时保持空白聊天窗口，等待用户首次发送消息时再创建新会话。

返回：

```json
{
  "deleted": true
}
```

`GET /api/agent/runs/{runId}/attachments/content?objectKey=...`

下载或预览当前登录用户拥有的指定 run 附件内容。后端会先校验 run 归属，再确认 `objectKey` 属于该 run 的原始附件或派生附件。该接口给前端历史附件展示使用，不使用内部 token，而是使用当前登录态 `X-Session-Id`。

响应：原始文件 bytes，`Cache-Control: no-store`。后端返回 `Content-Disposition: inline`，浏览器可直接预览的类型会尽量打开预览；前端仍会对 PDF blob 补齐 `application/pdf` 类型，避免对象存储或浏览器 MIME 推断不准导致直接下载。

`GET /api/agent/runs/{runId}/attachments`

查询当前登录用户拥有的指定 run 附件详情。该接口返回已持久化的原始附件、派生附件和文本处理片段，供后续历史附件详情页和“转入知识库”使用。

返回示例：

```json
[
  {
    "id": 1,
    "runId": 123,
    "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
    "parentAttachmentId": null,
    "sourceType": "ORIGINAL",
    "source": "upload",
    "fileName": "meeting.mp3",
    "contentType": "audio/mpeg",
    "modality": "audio",
    "objectKey": "agent-attachments/2026-07-10/...",
    "fileSize": 512000,
    "status": "audio_transcribed",
    "errorMessage": "",
    "sourceIndex": 0,
    "timestampSeconds": null,
    "pageNumber": null,
    "metadataJson": "{\"truncated\":false,\"charCount\":128}",
    "createdAt": "2026-07-10T10:00:00",
    "segments": [
      {
        "id": 10,
        "attachmentId": 1,
        "runId": 123,
        "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
        "segmentType": "asr_transcript",
        "title": "meeting.mp3",
        "content": "ASR 转写文本...",
        "charCount": 128,
        "sortOrder": 0,
        "pageNumber": null,
        "timestampStartSeconds": null,
        "timestampEndSeconds": null,
        "confidence": null,
        "metadataJson": "{\"truncated\":false,\"originalCharCount\":128}",
        "createdAt": "2026-07-10T10:00:00",
        "imported": true,
        "importedDocumentId": 42,
        "importedDocumentVersionId": 88,
        "importMode": "VERSION",
        "importedAt": "2026-07-12T10:30:00"
      }
    ]
  }
]
```

`segments[].imported*` 字段来自 `agent_attachment_knowledge_imports` 关系表，用于前端展示持久化的“已导入”状态；刷新页面后仍可看到该片段导入到了哪个知识文档和版本。

`GET /api/agent/runs/{runId}/attachments/preview-text?objectKey=...`

解析当前登录用户拥有的指定 run 文档附件，并返回纯文本预览。当前前端主要用于 DOCX：浏览器不能稳定原生渲染 Word 文件，因此先由后端复用文档解析器提取文本，再在前端弹层展示。

响应：`text/plain; charset=UTF-8`。该接口是预览能力，不改变附件内容，也不会把附件写入知识库。

`POST /api/agent/attachments/image-search`

使用文本查询已写入多模态向量库的图片资源，主要用于验证“文搜图”链路。检索范围限制为当前登录用户拥有的图片资源；传入 `conversationId` 时只检索指定会话下的原始图片、PDF 页面派生图和视频关键帧。该公开接口本身不改变附件内容，主要用于调试和管理侧验证；Agent 主链路使用 backend 内部接口完成同类召回。

请求示例：

```json
{
  "query": "红色学生证封面",
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "limit": 5
}
```

返回示例：

```json
[
  {
    "attachmentId": 12,
    "runId": 123,
    "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
    "fileName": "demo.mp4.frame-003.jpg",
    "contentType": "image/jpeg",
    "objectKey": "agent-attachments/2026-07-12/...",
    "source": "video_frame",
    "sourceType": "DERIVED",
    "pageNumber": null,
    "timestampSeconds": 8.4,
    "visionSummary": "画面中展示了...",
    "score": 0.8421
  }
]
```

当前 Agent 主链路也已接入历史视觉资源召回：路由判断为 `multimodal` 或 `both` 时，ai-service 会调用 backend 内部文搜图接口，把命中资源的文件名、页码/视频时间点、视觉摘要和相似度拼入最终回答上下文。若 `MULTIMODAL_ASSET_IMAGE_INPUT_ENABLED=true`，还会把前 `MULTIMODAL_ASSET_IMAGE_INPUT_MAX_COUNT` 个命中图片下载为 data URL，并作为 `image_url` 重新传给 Vision LLM。

`POST /api/agent/runs/{runId}/attachments/{attachmentId}/import-to-knowledge`

将当前登录用户拥有的某个附件整体导入知识库。后端会读取该附件下全部非空文本片段并按顺序合并入库。未传 `targetDocumentId` 时创建新的知识文档；传入 `targetDocumentId` 时作为已有知识文档的新版本入库并激活该版本。权限与知识库创建保持一致：仅 `ADMIN` 可操作。

如果本次附件范围内任意文本片段已经存在导入关系，后端会返回 `400 BAD_REQUEST`，提示刷新附件详情后选择未导入片段，避免重复沉淀同一附件内容。

请求示例：

```json
{
  "title": "附件：会议录音",
  "category": "Agent附件",
  "targetDocumentId": null
}
```

响应示例：

```json
{
  "documentId": 45,
  "versionId": 91,
  "title": "附件：会议录音",
  "category": "Agent附件",
  "importMode": "DOCUMENT"
}
```

`POST /api/agent/runs/{runId}/attachments/segments/{segmentId}/import-to-knowledge`

将当前登录用户拥有的指定附件文本片段手动导入知识库。未传 `targetDocumentId` 时创建新的知识文档；传入 `targetDocumentId` 时将该片段导入为已有知识文档的新版本。导入后复用现有知识库 `block -> chunk -> embedding -> Qdrant` 链路。权限与知识库创建保持一致：仅 `ADMIN` 可操作。

如果该文本片段已经存在导入关系，后端会返回 `400 BAD_REQUEST`。

请求示例：

```json
{
  "title": "附件片段：会议录音 / ASR转写文本",
  "category": "Agent附件",
  "targetDocumentId": null
}
```

响应示例：

```json
{
  "documentId": 42,
  "versionId": 87,
  "title": "附件片段：会议录音 / ASR转写文本",
  "category": "Agent附件",
  "importMode": "DOCUMENT"
}
```

`POST /api/agent/runs/{runId}/attachments/segments/import-to-knowledge`

将当前登录用户拥有的一组附件文本片段合并导入知识库。后端会按 `segmentIds` 顺序把多个片段拼成 Markdown 小节。未传 `targetDocumentId` 时创建新的知识文档；传入 `targetDocumentId` 时作为已有知识文档的新版本入库并激活该版本。

如果本次请求中任意文本片段已经存在导入关系，后端会返回 `400 BAD_REQUEST`，当前第一版不会自动跳过已导入片段。

请求示例：

```json
{
  "title": "会议附件片段合集",
  "category": "Agent附件",
  "segmentIds": [10, 11, 12],
  "targetDocumentId": 42
}
```

响应示例：

```json
{
  "documentId": 42,
  "versionId": 88,
  "title": "会议附件片段合集",
  "category": "Agent附件",
  "importMode": "VERSION"
}
```

`POST /api/agent/chat`

同步 Agent 对话接口。该接口当前仍保留，用于兼容和调试；前端主聊天入口已切换为异步 run + SSE 接口。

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

普通问答时，后端调用 ai-service 会转发会话 ID 和用户消息。问答阶段的 RAG 检索固定由 ai-service 完成：

```json
{
  "conversation_id": "conv-001",
  "message": "订单支付失败率升高，帮我排查"
}
```

### Agent 异步运行与 SSE 事件流

以下接口为 Phase 7 Agent 实时执行过程协议。当前已接入 `POST /api/agent/runs`、`POST /api/agent/runs/with-attachments`、`GET /api/agent/runs/{runId}` 和 `GET /api/agent/runs/{runId}/events?token=...`，并已接入后台执行器、ai-service 流式代理和前端流式展示。

`POST /api/agent/runs`

创建 Agent 异步运行任务。当前版本会校验当前用户是否拥有 `conversationId`，抢占当前会话运行锁，创建 `PENDING` 状态的 `agent_runs` 记录，返回 `runId` 和短期 `sseToken`，并把真正的 Agent 调用提交到后台线程池执行。

后台任务会将 run 状态推进为 `RUNNING -> COMPLETED / FAILED`。如果执行中触发人工确认，会进入 `WAITING_FOR_HUMAN`。成功时保存最终 answer、steps、citations 和 ticketSuggested；失败时保存 errorMessage。成功、失败和等待人工确认都会释放当前会话运行锁。

如果同一会话已经存在 `WAITING_FOR_HUMAN` run，提交新 run 会返回 `409 CONFLICT`，提示先处理待确认操作，避免新的 Agent run 覆盖尚未 resume 的 checkpoint。

请求：

```json
{
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "message": "订单支付失败率升高，帮我排查"
}
```

返回：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "PENDING",
  "sseToken": "短期订阅 token"
}
```

`POST /api/agent/runs/with-attachments`

创建带聊天附件的 Agent 异步运行任务。该接口使用 `multipart/form-data`，用于本轮问答临时参考附件。文本/文档附件会由后端复用文档解析器提取文本；图片附件会保存到 MinIO，并由 ai-service 通过内部附件下载接口转成 `data:image/...;base64` 后作为多模态 `image_url` 输入传给 LLM；如果 OCR 启用且识别出高置信度文本，backend 会把 OCR 文本写入本轮附件 `contentText`，ai-service 会同步拼入当前用户消息。音频附件会通过 ASR 转写为 transcript。视频附件会保存原视频，使用 ffprobe 获取视频时长，按全时长均匀抽取动态数量关键帧，并使用 ffmpeg 抽音频转写；关键帧会作为派生图片附件传给 ai-service。图片、PDF 页面派生图和视频关键帧还会调用 ai-service `/attachments/vision-summary` 生成视觉摘要，并作为 `vision_summary` 附件片段持久化。Image embedding 启用时，backend 会在附件资源落库后调用 ai-service `/embeddings/multimodal/image`，并把图片、PDF 页面派生图和视频关键帧写入独立 Qdrant collection。附件不会自动进入文本知识库、不作为长期记忆保存；run 创建后会持久化原始/派生附件和当前已生成的文本处理片段，管理员可在附件详情中手动导入知识库。

当前支持附件格式：`.txt`、`.md`、`.pdf`、`.docx`、`.xlsx`、`.csv`、`.png`、`.jpg`、`.jpeg`、`.webp`、`.mp3`、`.wav`、`.m4a`、`.mp4`、`.webm`、`.mov`、`.avi`。图片支持 Vision 输入和可选 OCR 补充文本；音频支持可选 ASR 转写并把 transcript 拼入本轮上下文；视频支持抽音频 ASR 和全时长均匀关键帧 Vision 输入；PDF 支持按页混合判断，低文本页会渲染成图片后走 OCR，低文本页和显著图片页会作为派生图片输入 Vision。

请求字段：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `conversationId` | string | 是 | 已创建且归属于当前用户的 Agent 会话 ID |
| `message` | string | 是 | 用户本轮问题 |
| `files` | file[] | 否 | 本轮临时附件，当前最多 3 个；普通附件单个最大 5 MB，视频附件单个最大 30 MB |

返回结构与 `POST /api/agent/runs` 相同。后端转发给 ai-service 的请求会在普通字段之外增加 `attachments`：

```json
{
  "conversation_id": "conv-001",
  "message": "请根据附件总结关键风险，并说明截图里有什么问题",
  "attachments": [
    {
      "fileName": "risk-report.pdf",
      "contentType": "application/pdf",
      "modality": "text",
      "objectKey": "agent-attachments/2026-07-01/...",
      "contentText": "解析后的附件文本片段...",
      "charCount": 12000,
      "truncated": true,
      "fileSize": 204800
    },
    {
      "fileName": "screen.png",
      "contentType": "image/png",
      "modality": "image",
      "objectKey": "agent-attachments/2026-07-01/...",
      "contentText": "OCR 识别出的高置信度文本，可为空",
      "charCount": 18,
      "truncated": false,
      "status": "image_ocr_ready",
      "errorMessage": "",
      "visionSummary": "视觉摘要文本，可为空",
      "fileSize": 102400
    },
    {
      "fileName": "meeting.mp3",
      "contentType": "audio/mpeg",
      "modality": "audio",
      "objectKey": "agent-attachments/2026-07-05/...",
      "contentText": "ASR 转写出的会议内容，可为空",
      "charCount": 20,
      "truncated": false,
      "status": "audio_transcribed",
      "errorMessage": "",
      "fileSize": 512000
    },
    {
      "fileName": "demo.mp4",
      "contentType": "video/mp4",
      "modality": "video",
      "objectKey": "agent-attachments/2026-07-05/...",
      "contentText": "视频音频转写和关键帧说明，可为空",
      "charCount": 80,
      "truncated": false,
      "status": "video_audio_transcribed",
      "errorMessage": "",
      "fileSize": 4096000,
      "derivedAttachments": [
        {
          "fileName": "demo.mp4.frame-001.jpg",
          "contentType": "image/jpeg",
          "modality": "image",
          "objectKey": "agent-attachments/2026-07-05/...",
          "source": "video_frame",
          "index": 1,
          "timestampSeconds": 0.0,
          "visionSummary": "关键帧视觉摘要文本，可为空"
        }
      ]
    }
  ]
}
```

`GET /api/agent/runs/{runId}/events?token=...`

订阅指定运行任务的 SSE 事件流。因为当前前端认证使用 `X-Session-Id`，原生 `EventSource`
不方便携带自定义 header，所以当前使用 `POST /api/agent/runs` 返回的短期 `sseToken`
完成订阅鉴权。

该接口当前由后端 `SseEmitter` 实现。订阅成功后，后台 Agent run 执行器会通过 `AgentRunEventHub`
把运行状态、步骤增量、回答增量和最终结果推给当前 SSE 连接；run 结束后仍会把完整结果写入
`agent_runs`，供刷新、断线兜底和历史查询使用。

当前事件类型：

```text
run_status
run_started
step
answer_delta
human_interrupt
completed
failed
heartbeat
```

事件示例：

```text
event: run_status
data: {"runId":123,"conversationId":"conversation-xxx","status":"RUNNING","updatedAt":"2026-06-05T15:30:00"}

event: step
data: {"runId":123,"index":0,"message":"识别用户意图"}

event: answer_delta
data: {"runId":123,"conversationId":"conversation-xxx","delta":"支付失败率升高可能与"}

event: human_interrupt
data: {"runId":123,"conversationId":"conversation-xxx","interruptId":"...","actionType":"create_ticket","toolCallId":"call-1","message":"是否创建该工单？","payload":{"title":"支付失败","description":"...","priority":"HIGH"},"allowedDecisions":["approve","edit","reject"]}

event: completed
data: {"runId":123,"conversationId":"conversation-xxx","status":"COMPLETED","answer":"...","steps":["..."],"citations":[]}
```

当前限制：

- `answer_delta` 只负责实时体验，不作为最终一致性来源。
- `completed` 事件仍会返回完整 answer、steps、citations 和 ticketSuggested，前端应以它修正最终状态。
- `human_interrupt` 表示本次 run 暂停等待人工确认；前端应展示确认卡片，并通过 resume 接口继续执行。
- 暂未实现断线后基于 `Last-Event-ID` 的事件补发；断线时前端应调用 `GET /api/agent/runs/{runId}` 兜底恢复。

`POST /api/agent/runs/{runId}/resume`

恢复处于 `WAITING_FOR_HUMAN` 的 Agent run。当前用户只能恢复自己的 run。后端会重新抢占会话运行锁、刷新
SSE token、清理旧的 `human_interrupt` 事件缓存，并调用 ai-service `/agent/chat/resume/stream` 继续执行。

请求示例：

```json
{
  "type": "approve"
}
```

拒绝：

```json
{
  "type": "reject",
  "reason": "用户拒绝执行该操作"
}
```

编辑后确认：

```json
{
  "type": "edit",
  "payload": {
    "title": "支付失败率升高",
    "description": "线上支付失败明显增加，请排查支付网关和下游渠道。",
    "priority": "URGENT"
  }
}
```

返回新的 SSE token：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "RUNNING",
  "sseToken": "新的短期订阅 token"
}
```

前端拿到新 token 后继续订阅：

```text
GET /api/agent/runs/{runId}/events?token=新的短期订阅 token
```

`GET /api/agent/runs/{runId}`

查询指定运行任务状态，用于前端兜底恢复或 SSE 断线后查询最终结果。当前用户只能查询自己的 run。

运行中返回：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "RUNNING",
  "answer": null,
  "steps": ["已创建任务", "正在调用 Agent"],
  "citations": [],
  "ticketSuggested": false,
  "errorMessage": null,
  "createdAt": "2026-06-05T10:00:00",
  "startedAt": "2026-06-05T10:00:01",
  "finishedAt": null,
  "updatedAt": "2026-06-05T10:00:02"
}
```

等待人工确认时返回：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "WAITING_FOR_HUMAN",
  "answer": null,
  "steps": ["等待人工确认：是否创建该工单？"],
  "citations": [],
  "ticketSuggested": false,
  "errorMessage": null,
  "createdAt": "2026-06-07T20:00:00",
  "startedAt": "2026-06-07T20:00:01",
  "finishedAt": null,
  "updatedAt": "2026-06-07T20:00:04"
}
```

完成后返回：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "COMPLETED",
  "answer": "支付失败率升高可能与网关超时、风控拦截或下游渠道异常有关...",
  "steps": ["已创建任务", "已检索知识库", "已生成回答"],
  "citations": ["knowledge://document/1/chunk/10?score=0.9100"],
  "ticketSuggested": true,
  "errorMessage": null,
  "createdAt": "2026-06-05T10:00:00",
  "startedAt": "2026-06-05T10:00:01",
  "finishedAt": "2026-06-05T10:00:08",
  "updatedAt": "2026-06-05T10:00:08"
}
```

失败后返回：

```json
{
  "runId": 123,
  "conversationId": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "status": "FAILED",
  "answer": null,
  "steps": ["已创建任务", "调用 Agent 失败"],
  "citations": [],
  "ticketSuggested": false,
  "errorMessage": "LLM 服务暂时不可用",
  "createdAt": "2026-06-05T10:00:00",
  "startedAt": "2026-06-05T10:00:01",
  "finishedAt": "2026-06-05T10:00:03",
  "updatedAt": "2026-06-05T10:00:03"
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

### 内部 Agent 工具接口

`GET /api/internal/agent-tools/tickets/search`

供 ai-service 的 `search_tickets` 工具调用，不直接提供给前端。该接口使用内部共享 token 鉴权：

```http
X-Internal-Agent-Token: dev-agent-tool-token
```

查询参数：

```text
keyword: 可选，匹配工单标题或描述
status: 可选，OPEN / IN_PROGRESS / RESOLVED / CLOSED
priority: 可选，LOW / MEDIUM / HIGH / URGENT
limit: 可选，默认 10，最大 50
```

返回：

```json
{
  "success": true,
  "data": [
    {
      "id": 1,
      "title": "支付失败",
      "description": "支付网关超时",
      "priority": "HIGH",
      "status": "OPEN",
      "assignee": null,
      "createdAt": "2026-06-06T19:30:00",
      "updatedAt": "2026-06-06T19:30:00"
    }
  ],
  "message": "ok"
}
```

`GET /api/internal/agent-tools/attachments/content`

供 ai-service 下载聊天附件原始 bytes，用于本地多模态图片转 `data:image/...;base64`。该接口不直接提供给前端，使用内部共享 token 鉴权，并限制 `objectKey` 必须位于 `agent-attachments/` 前缀下。

```http
X-Internal-Agent-Token: dev-agent-tool-token
```

查询参数：

```text
objectKey: 必填，聊天附件对象存储 key，例如 agent-attachments/2026-07-01/xxx-screen.png
contentType: 可选，用于返回响应 Content-Type，例如 image/png
```

响应：原始文件 bytes，`Cache-Control: no-store`。

`POST /api/internal/agent-tools/attachments/image-search`

供 ai-service 在 Agent 主链路中检索历史图片、PDF 页面图和视频关键帧。该接口不直接提供给前端，使用内部共享 token 鉴权；`ownerUsername` 由 backend 调用 ai-service 时写入请求体，再由 ai-service 原样传回内部接口，用于限制检索范围。

```http
X-Internal-Agent-Token: dev-agent-tool-token
```

请求：

```json
{
  "query": "红色学生证封面",
  "ownerUsername": "admin",
  "conversationId": "conversation-xxx",
  "limit": 3
}
```

返回结构与 `POST /api/agent/attachments/image-search` 相同。
`POST /api/internal/agent-tools/tickets`

供 ai-service 的 `create_ticket` 敏感写工具调用，不直接提供给前端。该接口同样使用内部共享 token 鉴权：

```http
X-Internal-Agent-Token: dev-agent-tool-token
```

请求：

```json
{
  "title": "支付失败率升高",
  "description": "线上支付失败明显增加，请排查支付网关和下游渠道。",
  "priority": "HIGH"
}
```

该接口由 Agent 人工确认链路调用。正常流程是：Agent 先生成工具调用草稿，ai-service 触发
`human_interrupt`，前端确认 / 拒绝 / 编辑后调用 resume；只有批准或编辑后批准时，ai-service 才会调用该内部接口。

返回：

```json
{
  "success": true,
  "data": {
    "id": 12
  },
  "message": "ok"
}
```

ai-service 工具会把该 `id` 与原始创建 payload 合并为结构化工具结果，再通过 `ToolMessage` 交回 LLM。

`PATCH /api/internal/agent-tools/tickets/{id}/status`

供 ai-service 的 `update_ticket_status` 写工具调用，不直接提供给前端。该接口同样使用内部共享 token 鉴权，
并复用 backend `TicketService.updateStatus(...)` 的状态流转规则。

```http
X-Internal-Agent-Token: dev-agent-tool-token
```

请求：

```json
{
  "status": "IN_PROGRESS"
}
```

状态流转仍遵循：

```text
OPEN -> IN_PROGRESS / CLOSED
IN_PROGRESS -> RESOLVED / OPEN
RESOLVED -> CLOSED / IN_PROGRESS
CLOSED -> 不可再流转
```

该接口由 `update_ticket_status` 工具内部人工确认链路调用。正常流程是：Agent 生成工具调用，
工具内部触发 `interrupt(...)`，前端确认 / 拒绝 / 编辑后调用 resume；只有批准或编辑后批准时，
ai-service 才会调用该内部接口。

返回：

```json
{
  "success": true,
  "data": {
    "id": 1,
    "title": "支付失败",
    "description": "支付网关超时",
    "priority": "HIGH",
    "status": "IN_PROGRESS",
    "assignee": null,
    "createdAt": "2026-06-06T19:30:00",
    "updatedAt": "2026-06-08T20:30:00"
  },
  "message": "ok"
}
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
    "activeVersionId": 2,
    "contentType": "MARKDOWN",
    "status": "ACTIVE",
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
file: .txt、.md、.pdf、.docx、.xlsx 或 .csv 文件，最大 5MB
```

处理结果：

```text
原始文件 -> MinIO bucket workpilot-knowledge
主文档元数据 -> knowledge_documents
版本元数据 -> knowledge_document_versions v1
解析文本 -> knowledge_document_versions.content_text
结构化解析块 -> knowledge_document_versions.parsed_blocks_json
block-aware 切分 -> knowledge_chunks.document_version_id / source_block_type / source_metadata_json
embedding -> Qdrant named dense/sparse vectors
主文档 active_version_id -> v1
```


`POST /api/knowledge/documents/{id}/versions`

为已有知识文档上传新版本。这里的 `{id}` 是 `knowledge_documents.id`，由文档列表接口返回；前端不通过标题或文件名判断新旧文档。

请求类型：`multipart/form-data`

字段：

```text
file: .txt、.md、.pdf、.docx、.xlsx 或 .csv 文件，最大 5MB
```

处理结果：

```text
原始文件 -> MinIO bucket workpilot-knowledge
新版本元数据 -> knowledge_document_versions
新版本 block-aware 切分 -> knowledge_chunks.document_version_id / source_block_type / source_metadata_json
embedding -> Qdrant named dense/sparse vectors
新版本 -> INDEXED
主文档 active_version_id -> 新版本 ID
旧版本 -> ARCHIVED
Qdrant 新版本 isActiveVersion=true，旧版本 isActiveVersion=false
```

返回：

```json
{
  "success": true,
  "data": {
    "versionId": 2
  },
  "message": "ok"
}
```

`GET /api/knowledge/documents/{id}/versions`

查询指定知识文档的版本历史。管理员、操作员和只读用户均可查看。列表接口不会返回 `contentText` 长文本，避免版本历史响应过大。

返回示例：

```json
[
  {
    "id": 2,
    "documentId": 1,
    "versionNo": 2,
    "contentType": "MARKDOWN",
    "status": "INDEXED",
    "fileName": "runbook-v2.md",
    "fileSize": 2048,
    "indexError": null,
    "createdAt": "2026-06-27T10:00:00",
    "indexedAt": "2026-06-27T10:00:08"
  }
]
```


`GET /api/knowledge/documents/{id}/detail`

查询知识文档详情和版本历史。管理员、操作员和只读用户均可查看。

返回示例：

```json
{
  "document": {
    "id": 1,
    "title": "支付系统排障手册",
    "category": "SRE",
    "activeVersionId": 2,
    "contentType": "MARKDOWN",
    "status": "ACTIVE",
    "fileName": "runbook-v2.md",
    "fileSize": 2048
  },
  "versions": [
    {
      "id": 2,
      "documentId": 1,
      "versionNo": 2,
      "contentType": "MARKDOWN",
      "status": "INDEXED",
      "fileName": "runbook-v2.md",
      "fileSize": 2048,
      "indexError": null,
      "createdAt": "2026-06-29T10:00:00",
      "indexedAt": "2026-06-29T10:00:08"
    }
  ]
}
```

`GET /api/knowledge/documents/{id}/versions/{versionId}/chunks`

查询指定知识文档版本实际入库的 chunk 列表，用于详情页查看版本切片内容和索引状态。

返回示例：

```json
{
  "documentId": 1,
  "versionId": 2,
  "chunks": [
    {
      "id": 42,
      "documentId": 1,
      "documentVersionId": 2,
      "chunkIndex": 0,
      "chunkType": "SECTION",
      "sectionTitle": "支付失败排查",
      "headingPath": "支付系统/支付失败排查",
      "sourceBlockType": "PARAGRAPH",
      "sourceMetadataJson": "{\"pageNumber\":\"3\",\"headingPath\":\"支付系统/支付失败排查\"}",
      "content": "支付失败排查步骤...",
      "charCount": 128,
      "embeddingStatus": "INDEXED",
      "vectorId": "knowledge-2-0",
      "indexedAt": "2026-06-29T10:00:08"
    }
  ]
}
```

`GET /api/knowledge/documents/{id}/versions/diff?baseVersionId=1&targetVersionId=2`

对比同一知识文档下两个版本的 chunk 差异。当前实现按 heading、section、chunkType 和 chunkIndex 生成结构键，对齐后判断内容是否新增、删除、变更或未变更。

返回示例：

```json
{
  "documentId": 1,
  "baseVersionId": 1,
  "targetVersionId": 2,
  "baseChunkCount": 10,
  "targetChunkCount": 12,
  "addedCount": 2,
  "removedCount": 0,
  "changedCount": 1,
  "unchangedCount": 9,
  "items": [
    {
      "changeType": "CHANGED",
      "key": "支付系统/支付失败排查|支付失败排查|SECTION|0",
      "baseChunkIndex": 0,
      "targetChunkIndex": 0,
      "chunkType": "SECTION",
      "sectionTitle": "支付失败排查",
      "headingPath": "支付系统/支付失败排查",
      "baseCharCount": 120,
      "targetCharCount": 128,
      "basePreview": "旧版本片段预览...",
      "targetPreview": "新版本片段预览..."
    }
  ]
}
```

`POST /api/knowledge/documents/{id}/versions/{versionId}/retry-index`

重试索引指定知识文档版本。仅管理员可调用；目标版本必须属于当前文档，且版本状态必须为 `INDEX_FAILED`。停用文档不能直接重试索引，避免重试动作意外重新激活停用文档。

处理结果：

```text
目标版本 -> INDEXING
重新索引 PENDING chunk 或补齐失败前未完成的 chunk
成功后目标版本 -> INDEXED
knowledge_documents.active_version_id -> versionId
同文档其他非删除版本 -> ARCHIVED
Qdrant 目标 versionId 点 isActiveVersion=true
```

返回：

```json
{
  "retried": true
}
```
`POST /api/knowledge/documents/{id}/versions/{versionId}/activate`

将指定历史版本重新激活为当前版本。目标版本必须属于当前文档，且状态为 `INDEXED` 或 `ARCHIVED`。已删除版本不能激活；停用文档需要先启用后再切换版本。

处理结果：

```text
knowledge_documents.active_version_id -> versionId
knowledge_documents 当前文件快照 -> 目标版本快照
目标版本 -> INDEXED
同文档其他非删除版本 -> ARCHIVED
Qdrant 同 documentId 旧点 isActiveVersion=false
Qdrant 目标 versionId 点 isActiveVersion=true，documentStatus=ACTIVE，versionStatus=INDEXED
```

返回：

```json
{
  "activated": true
}
```

`DELETE /api/knowledge/documents/{id}/versions/{versionId}`

软删除指定知识文档版本。当前激活版本不能直接删除；非激活版本会标记为 `DELETED`，保留 MySQL 记录、chunk、Qdrant point 和 MinIO 文件。管理员可后续通过版本物理清理接口手动清理。

返回：

```json
{
  "deleted": true
}
```


`GET /api/knowledge/documents/deleted`

查询已软删除的知识文档，供管理员在前端“已删除文档”区域执行手动物理清理。

`POST /api/knowledge/documents/{id}/purge`

物理清理已软删除的知识文档。仅管理员可调用。该操作会删除主文档记录、全部版本记录、`knowledge_chunks`、Qdrant points 和 MinIO 原文件，不可恢复。

返回：

```json
{
  "purged": true
}
```

`POST /api/knowledge/documents/{id}/versions/{versionId}/purge`

物理清理已软删除的知识文档版本。仅管理员可调用。目标版本必须为 `DELETED`，且不能是当前激活版本。该操作会删除版本记录、该版本 chunk、Qdrant points 和 MinIO 原文件，不可恢复。

返回：

```json
{
  "purged": true
}
```
`POST /api/knowledge/documents/{id}/deactivate`

停用主文档。停用后主文档状态为 `INACTIVE`，Qdrant 中该文档全部 point 会标记为 `isActiveVersion=false`、`documentStatus=INACTIVE`，默认 RAG 不再召回该文档。停用不会改变历史版本状态。

返回：

```json
{
  "deactivated": true
}
```

`POST /api/knowledge/documents/{id}/activate`

重新启用主文档。后端会校验主文档存在当前 `activeVersionId`，并将该版本重新标记为 Qdrant 当前激活版本。

返回：

```json
{
  "activated": true
}
```

`DELETE /api/knowledge/documents/{id}`

软删除主文档。后端会写入 `knowledge_documents.deleted_at`，将文档状态置为 `DELETED`，把该文档下全部历史版本标记为 `DELETED`，并同步 Qdrant payload 为不可检索状态。

返回：

```json
{
  "deleted": true
}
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
知识文档版本上传
知识文档版本激活
知识文档版本重试索引
知识文档版本删除
知识文档停用
知识文档启用
知识文档删除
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

`POST /agent/chat/stream`

ai-service 内部流式 Agent 接口，主要供 backend `AgentClient.streamChat(...)` 调用，不直接暴露给前端。
请求体与 `/agent/chat` 相同：

```json
{
  "conversation_id": "conv-001",
  "message": "订单支付失败率升高，帮我排查"
}
```

响应类型为 `text/event-stream`。当前 ai-service 使用 LangGraph `agent.stream(...)`，
`stream_mode=["updates", "custom"]`：

- `updates` 用于观察节点完成后的状态更新，并映射为可展示的 `step` 或最终 `completed` / `failed`。
- `custom` 用于最终回答节点主动写出的 `answer_delta`。
- 最终回答节点内部调用 LangChain ChatModel `stream(...)`，把模型 chunk 聚合为最终 `AIMessage`，同时逐段写出 `answer_delta`。

事件示例：

```text
event: step
data: {"type":"step","message":"识别用户意图"}

event: answer_delta
data: {"type":"answer_delta","delta":"支付失败率升高可能与"}

event: completed
data: {"type":"completed","response":{"conversationId":"conv-001","answer":"...","steps":["..."],"citations":[]}}
```

注意：当前没有使用全局 `stream_mode="messages"` 直接把所有 LLM chunk 推给前端，因为 WorkPilot
图中存在检索路由、追问改写、摘要、rerank 等内部 LLM 调用。只在最终回答节点写出 `answer_delta`，
可以避免把内部结构化输出或调试内容暴露给前端。

`POST /agent/chat/resume/stream`

ai-service 内部 resume 流式 Agent 接口，主要供 backend `AgentClient.streamResume(...)` 调用，不直接暴露给前端。
它会使用同一个 `conversation_id` 作为 LangGraph `thread_id`，并用 `Command(resume=...)` 恢复此前
`interrupt(...)` 暂停的 graph。

请求：

```json
{
  "conversation_id": "conversation-0f6c7b8e-2b9f-4a8c-9e64-8f3bdb0e22a1",
  "resume": {
    "type": "approve"
  }
}
```

响应类型为 `text/event-stream`，事件类型与 `/agent/chat/stream` 保持一致，可能继续返回 `step`、
`answer_delta`、`completed` 或 `failed`。如果恢复后又遇到新的人工确认，也可以再次返回 `human_interrupt`。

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
