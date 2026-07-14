# 架构设计

## 设计目标

WorkPilot 的核心目标是把 Agent 放进企业真实流程里：它不只回答问题，还要能检索企业知识、调用受控工具、触发工单、等待人工确认，并把处理结果沉淀回知识库。

## 服务划分

```text
Vue Web
  |
  v
Spring Boot backend
  |-- MySQL: 用户、权限、工单、知识库文档/版本/chunk 元数据、审计日志
  |-- Redis Session: 登录态与角色缓存
  |-- MinIO: 文档和附件对象存储
  |
  v
FastAPI ai-service
  |-- LangGraph: Agent 状态机
  |-- LangChain: 模型与工具适配
  |-- Qdrant: 向量检索
  |-- Redis Checkpoint: thread 短期记忆、TTL 与跨进程恢复
  |-- backend 内部接口: 业务工具查询与受控写操作
```

## 后端职责

- 认证、授权、审计
- 知识库文档版本治理：首次上传、上传新版本、激活版本、归档旧版本
- 工单、知识库文档/版本、用户、团队等业务模型
- 与 AI 服务通信
- 控制哪些工具允许被 Agent 调用
- 为 Agent 只读业务工具提供内部接口，例如工单查询 `search_tickets`
- 为 Agent 敏感写工具提供内部接口，例如人工确认后的 `create_ticket` 和 `update_ticket_status`
- 代理 ai-service 的 `human_interrupt` / `resume` 流式事件，并维护 `WAITING_FOR_HUMAN` run 状态
- 持久化 Agent 聊天附件资源、派生资源和处理文本，并支持管理员手动将附件片段导入知识库
- 保存 Agent 执行轨迹和用户反馈

## AI 服务职责

- 问答阶段的 query embedding、向量检索、过滤和 rerank
- Agent 工作流编排
- 短期记忆恢复、上下文窗口裁剪和较早对话摘要
- 工具调用参数生成
- 通过 backend 内部接口执行只读业务工具，不直接访问业务数据库
- 通过 LangGraph `interrupt/resume` 实现敏感写工具的人工确认
- 回答生成和引用来源整理
- 失败回退和人工确认节点

当前文档上传、版本管理、切分和索引写入仍由 backend 负责；ai-service 负责问答阶段的 query embedding、
Qdrant 检索、active version 过滤、rerank 和上下文拼装。
知识库版本治理当前采用“主文档 + 多版本 + active version filter”模型：`knowledge_documents.id` 表示稳定文档身份，`knowledge_document_versions.version_no` 表示版本号，`knowledge_documents.active_version_id` 指向当前可检索版本。Qdrant 中旧版本 point 默认保留，但 ai-service 检索只允许 `isActiveVersion=true`、`documentStatus=ACTIVE`、`versionStatus=INDEXED` 的片段进入 RAG。

当前多模态附件可以作为本轮 `image_url`、OCR 文本、ASR transcript 或文档解析文本参与回答；已生成的文本处理结果可持久化并手动入库。Vision summary 持久化第一版已接入，image embedding 索引第一版也已接入：图片、PDF 页面图和视频关键帧会写入独立 Qdrant collection，并可通过文搜图调试接口验证召回。Agent 主链路已接入历史视觉资源召回：命中资源的视觉摘要会进入回答上下文，配置启用时还会把少量命中图片重新作为 `image_url` 发给 Vision LLM。

当前 `search_tickets` 工具已经接入：ai-service 生成工具调用参数后，通过 backend
`GET /api/internal/agent-tools/tickets/search` 查询工单，并使用 `X-Internal-Agent-Token`
完成内部鉴权。

当前 `create_ticket` 敏感写工具也已经接入：ai-service 先触发 `human_interrupt`，前端确认 / 拒绝 / 编辑后，
backend 调用 ai-service resume stream。只有确认或编辑后确认时，ai-service 才会通过 backend
`POST /api/internal/agent-tools/tickets` 创建真实工单。

当前 `update_ticket_status` 写工具也已经接入：它采用工具内部 `interrupt(...)`，前端确认 / 拒绝 / 编辑后，
ai-service resume 回同一 graph，并在工具函数内继续调用 backend
`PATCH /api/internal/agent-tools/tickets/{id}/status` 修改工单状态。

## 两个 Redis 的职责

| 服务 | 当前用途 | 生命周期 |
|---|---|---|
| `redis` | backend 登录 Session，保存 `sessionId -> 当前用户` | 登录会话级 |
| `redis-checkpoint` | LangGraph checkpointer，保存 `thread_id -> checkpoint 历史` | 对话 thread 级，默认 TTL 7 天且读取续期 |

两者应保持隔离。登录 Session 解决“当前请求是谁”，checkpoint 解决“同一段对话如何恢复上一轮 State”。

## 前端职责

- Agent 工作台
- 知识库管理：文档列表、首次上传、当前版本展示、上传新版本
- 工单流转
- Agent 历史会话展示、历史 run 详情、历史附件预览和历史回答转工单
- 人工确认卡片：展示待执行 payload，支持确认、拒绝和编辑后确认
- 工具配置
- 执行轨迹可视化
- 主流聊天页交互：左侧会话栏、右侧聊天线程、底部固定输入框、历史图片内嵌、PDF 浏览器预览和 DOCX 文本预览
- 系统管理
