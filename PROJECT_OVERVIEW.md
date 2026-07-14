# WorkPilot 项目说明

## 项目定位

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。

它不是一个单纯的聊天机器人，而是一个能进入企业工作流的 AI 助手。项目目标是把“知识检索、Agent 分析、工单流转、人工处理、知识沉淀”串成一个完整闭环。

核心流程：

```text
用户提问 -> 知识检索 -> Agent 分析 -> 工单流转 -> 人工处理 -> 知识沉淀
```

## 核心概念

### Agent

Agent 是系统里的 AI 助手。

它负责接收用户问题，分析问题意图，检索企业知识库，判断是否需要调用工具或转交人工处理，并返回可解释的执行结果。

当前 Agent 已接入真实 LLM、LangGraph、信息来源路由、RAG、工具调用、Qdrant native hybrid 召回、本地 model rerank、Redis 持久化短期记忆、长对话输入窗口裁剪、较早消息摘要、异步 run、SSE 执行事件、最终回答流式输出、会话历史展示、历史附件预览、历史回答转工单、聊天附件、图片多模态输入、图片 OCR 补充文本、音频 ASR、视频抽音频/抽关键帧、历史视觉资源召回、命中图片重传 Vision LLM、只读工单查询工具 `search_tickets`、联网搜索工具 `web_search`，以及基于 LangGraph `interrupt/resume` 的人工确认写操作链路。
当前写工具包括节点级人工确认样例 `create_ticket` 和工具内部 `interrupt` 样例 `update_ticket_status`。RAG 第一轮增强闭环已完成，知识库文档管理已完成版本治理和文档状态治理：新版本上传后会自动归档旧版本、激活新版本；前端支持文档详情、版本历史、版本 chunk 查看、版本差异对比、索引失败重试、历史版本回滚、版本软删除、主文档停用/启用/软删除和手动物理清理；问答检索只召回当前激活且文档状态为 `ACTIVE` 的版本。

### 知识库

知识库用于保存企业内部文档和经验材料，例如：

- 排障手册
- 操作流程
- 制度文档
- 产品说明
- 历史问题复盘

知识库当前已支持文档上传、版本管理、版本历史查看、历史版本回滚、版本软删除、主文档停用/启用/软删除、内容解析、结构化 block 持久化、block-aware 切分、dense/sparse embedding、写入 Qdrant named vectors、后端检索服务、检索调试接口，并已把检索到的 chunk 内容传给 AI 服务用于生成回答；前端也会以引用卡片展示知识库来源。文档主记录通过 `active_version_id` 指向当前版本，历史版本保留在 `knowledge_document_versions`，旧版本 chunk 与向量保留但不参与默认 RAG 召回；停用或删除的主文档也不会参与默认 RAG 召回。

### 工单

工单是一条需要被跟进处理的任务记录。

当一个问题不能只靠 Agent 回答解决，而是需要人工介入时，就应该创建工单。

典型工单示例：

```text
标题：支付失败率升高
描述：Agent 初步判断可能和支付网关超时有关，需要 SRE 介入排查
优先级：HIGH
状态：OPEN
处理人：暂未分配
```

当前工单状态流转：

```text
OPEN -> IN_PROGRESS -> RESOLVED -> CLOSED
```

系统支持的合法流转：

```text
OPEN -> IN_PROGRESS / CLOSED
IN_PROGRESS -> RESOLVED / OPEN
RESOLVED -> CLOSED / IN_PROGRESS
CLOSED -> 不可再流转
```

## 项目模块

```text
web/          Vue 3 + TypeScript + Vite 前端后台
backend/      Spring Boot + MyBatis 后端业务服务
ai-service/   FastAPI Agent/RAG 服务
infra/        MySQL、Redis、MinIO、Qdrant 等基础设施
docs/         架构、接口、路线图等文档
```

## 技术栈

### 前端

- Vue 3
- TypeScript
- Vite

### 后端

- Java 21
- Spring Boot 3
- MyBatis
- Maven
- MySQL
- Springdoc OpenAPI
- Qdrant HTTP API / 官方 Qdrant Java client

### AI 服务

- Python
- FastAPI
- LangGraph
- LangChain
- Qdrant

### 基础设施

- Docker Compose
- MySQL
- Redis
- MinIO
- Qdrant

## 当前业务链路

### 登录和权限链路

```text
web 登录 -> backend /api/auth/login -> Redis session
web 请求 -> X-Session-Id -> RoleInterceptor -> @RequireRole
```

执行过程：

1. 用户调用登录接口。
2. 后端校验账号密码，生成 `sessionId`。
3. Redis 保存 `sessionId -> 当前用户身份和角色`。
4. 前端保存 `CurrentUser` 到 `localStorage`，并在请求中携带 `X-Session-Id`。
5. 页面刷新后，前端从 `localStorage` 恢复当前用户和请求头。
6. 后端拦截器从 Redis 会话恢复用户角色，对 `@RequireRole` 接口做权限校验。
7. Redis session 过期或无效时，接口返回 `401`，前端清理本地登录态并回到登录页。

### Agent 对话链路

```text
web -> backend /api/agent/runs -> backend SSE events -> ai-service /agent/chat/stream
```

执行过程：

1. 用户在前端 Agent 工作台输入问题。
2. 前端调用后端 `POST /api/agent/runs` 创建异步 run；如果本轮带附件，则调用 `POST /api/agent/runs/with-attachments`。后端校验会话归属并抢占同一会话运行锁。
3. 前端拿到 `runId` 和短期 `sseToken` 后，用 `EventSource` 订阅 `GET /api/agent/runs/{runId}/events?token=...`。
4. 后端后台线程通过 `AgentClient.streamChat(...)` 调用 ai-service `/agent/chat/stream`；带文本/文档附件时复用后端文档解析器提取文本；带图片附件时后端保存 MinIO objectKey，并可调用本机 Tesseract OCR 识别图片文字；带音频附件时调用 ASR 转写；带视频附件时保存原视频，使用 ffprobe 获取视频时长，按全时长均匀抽取动态数量关键帧，并使用 ffmpeg 抽音频转写。
5. AI 服务通过 LangGraph / LangChain streaming 产出执行事件和 `answer_delta`。文本/文档附件、OCR 文本、ASR transcript 和视频音频转写会拼入本轮 user text；图片附件和视频均匀关键帧派生图片以多模态 message content 的 `image_url` 传入。附件文本内容默认不自动进入文本知识库或长期记忆；图片、PDF 页面派生图和视频关键帧会在 image embedding 启用时写入独立多模态 Qdrant collection。
6. 后端通过 `AgentRunEventHub` 转发 `run_status`、`step`、`answer_delta`、`completed`、`failed` 等 SSE 事件。
7. 前端实时展示执行轨迹，并用缓冲渲染层平滑显示最终回答增量。聊天页面采用左侧会话栏、右侧聊天线程和底部固定输入框；切换新对话时先进入空白聊天窗口，首次发送消息时才创建后端会话。
8. Agent 结束后，后端将完整回答、步骤、引用、附件元数据和工单建议写入 `agent_runs`，前端以 `completed` 完整结果修正最终状态，并在历史聊天中展示图片附件、PDF 浏览器预览入口、DOCX 文本预览入口和其他附件下载兜底。
9. 如果 Agent 建议人工介入，前端可以一键创建真实工单。

### 工单链路

```text
web -> backend /api/tickets -> MySQL tickets
```

当前支持：

- 创建知识文档元数据
- 通过真实表单上传 `.txt` / `.md` / `.pdf` / `.docx` / `.xlsx` / `.csv` 文档
- 首次上传会创建 `knowledge_documents` 主记录和 `knowledge_document_versions` 的 v1
- 前端文档列表展示 `activeVersionId`，管理员可在指定文档行上传新版本
- 上传新版本时通过路径中的文档 ID 绑定原文档，不通过文件名或标题自动判断
- 原始文件保存到 MinIO，版本文件名、对象 key、文件大小和解析文本写入 MySQL
- 解析层已输出 `contentText` 和 `ParsedDocumentBlock`，结构化 block 会保存到 `knowledge_document_versions.parsed_blocks_json`
- chunker 优先消费 `ParsedDocumentBlock` 并写入 `knowledge_chunks.document_version_id`、`source_block_type` 和 `source_metadata_json`；结构化结果为空时回退 `contentText` 切分
- 上传后自动生成 dense/sparse embedding 并写入 Qdrant
- 新版本索引成功后，`knowledge_documents.active_version_id` 指向新版本，旧版本标记为 `ARCHIVED`
- Qdrant payload 写入 `documentVersionId`、`versionNo`、`isActiveVersion`、`documentStatus` 和 `versionStatus`
- ai-service 检索时过滤 `isActiveVersion=true`、`documentStatus=ACTIVE`、`versionStatus=INDEXED`，避免旧版本、停用文档和删除文档参与默认 RAG 召回
- 前端支持查看文档详情、版本历史、版本 chunk 内容和版本差异对比，管理员可对 `INDEX_FAILED` 版本重试索引，也可回滚到历史 `INDEXED` / `ARCHIVED` 版本
- 管理员可软删除非当前激活版本；当前激活版本不能直接删除
- 管理员可停用、启用或软删除主文档；停用只隔离检索，删除会软删主文档并将全部历史版本标记为 `DELETED`
- 查询知识文档列表

## 数据表

当前 MySQL 初始化脚本位于：

```text
infra/mysql/init/001_schema.sql
```

已包含基础表：

- `users`：用户
- `knowledge_documents`：知识库文档主记录，保存当前激活版本 ID 和当前版本快照
- `knowledge_document_versions`：知识库文档历史版本，保存版本号、文件快照、解析文本、结构化解析块、索引状态和失败原因
- `knowledge_chunks`：知识库文档切分片段，通过 `document_version_id` 绑定具体版本，并保存来源 block 类型和定位元数据
- `tickets`：工单
- `agent_runs`：Agent 运行记录
- `audit_logs`：操作审计日志

## 已完成功能

- 项目骨架
- Docker Compose 基础设施配置
- Vue 前端后台骨架
- Spring Boot 后端服务骨架
- FastAPI AI 服务骨架
- MySQL 初始化表结构
- 健康检查接口
- Agent 对话接口
- AI 服务初始 mock workflow，后续已升级为真实 LLM + LangGraph 工作流
- 后端调用 AI 服务
- AI 服务不可用时的后端 fallback
- Agent 运行记录落库
- 工单创建与列表
- 工单状态流转
- Agent 一键创建工单
- 知识库文档创建与列表
- 前端工单真实创建表单
- 前端知识库 `.txt` / `.md` / `.pdf` / `.docx` / `.xlsx` / `.csv` 上传表单
- 前端知识库文档列表支持上传新版本，使用后端返回的文档 ID 调用 `POST /api/knowledge/documents/{id}/versions`
- 前端知识库文档列表支持查看详情、版本历史、版本 chunk、版本差异对比、索引失败重试、历史版本回滚、非激活版本软删除、主文档停用/启用/软删除和手动物理清理
- MinIO 文档原文件保存
- 知识库文档解析，解析文本写入 `content_text`，结构化 block 写入 `parsed_blocks_json`
- 知识库结构化 block 感知切分，chunk 内容写入 `knowledge_chunks`，并通过 `document_version_id` 绑定具体版本，同时保存 `source_block_type` 和 `source_metadata_json`
- 上传后自动完成版本创建、切片、索引和激活；当前主文档状态更新为 `ACTIVE`，版本状态为 `INDEXED`，旧版本状态为 `ARCHIVED`
- Embedding 抽象和 mock 实现
- 知识库索引编排，`PENDING` chunk 可标记为 `INDEXED`
- VectorStore 抽象和 Qdrant 写入实现，索引流程已通过 VectorStore 返回 `vectorId`
- 上传知识文档或新版本后自动执行标题/段落感知切分和索引，当前索引目标为 Qdrant collection `workpilot_knowledge_chunks_hybrid`
- 知识检索服务，输入问题后生成查询向量并调用 Qdrant search 返回相关 chunk
- 知识检索调试接口：`POST /api/knowledge/search`
- Agent 对话已接入知识检索命中结果，并返回真实 `knowledge://...` citations
- Agent 问答阶段固定由 ai-service 执行 RAG 检索；backend 调用 ai-service 时只传 `conversation_id` 和 `message`
- 前端 Agent 工作台已将知识库 citations 展示为引用卡片
- 第三方客户端配置收敛：`MinioClient`、`QdrantClient`、AI 服务 `RestClient` 已统一声明为 Spring Bean，相关配置已通过 `@ConfigurationProperties` 管理
- Embedding provider 可配置：当前 native hybrid 路线使用 `EMBEDDING_PROVIDER=ai-service`，由 ai-service 返回 dense embedding 和 FastEmbed sparse embedding；mock provider 仍用于测试
- 后端支持启动时自动加载项目 `.env`
- 引用来源增强：Agent 引用卡片已展示文档标题、文件名、片段 ID、相似度和命中片段预览
- ai-service 已接入真实 LLM：通过 Pydantic Settings 加载配置，LLM 客户端懒加载，workflow 基于知识片段生成回答并保留 fallback
- ai-service prompt 已区分知识问答和普通对话：稳定行为规则放在 `SYSTEM_PROMPT`，user message 只承载本轮用户问题和知识片段；无知识片段时仍可自然回应问候、自我介绍、用户偏好和“你是谁”等会话问题
- ai-service 可观测性：`/health` 暴露 LLM 配置状态和进程内 fallback 计数，日志记录 LLM 调用耗时和失败异常类型，支持通过 `LOG_LEVEL` 配置日志级别
- ai-service 已新增 query embedding、sparse embedding、Qdrant native hybrid search 和 retrieval 编排模块；workflow 会自行完成问答阶段知识检索，并只召回当前激活、文档状态为 `ACTIVE`、版本状态为 `INDEXED` 的知识片段
- 后端索引写入 Qdrant 时已补充 `documentTitle`、`fileName` payload
- backend 已移除 Agent 问答阶段的 `RAG_SEARCH_LOCATION` 切换和知识片段传递逻辑
- ai-service `/health` 已暴露 Qdrant URL、collection 和 RAG topK
- Agent 已支持 LangChain 原生工具调用：当前提供 `get_current_time`，并通过白名单执行器限制可调用工具；无知识命中时仍会进入 LLM 工具选择；时间工具已完成真实联调
- 新增 `docs/langchain-tool-calling.md`，记录当前手写工具调用循环的底层原理和后续演进方向
- 新增 `docs/langchain-messages-and-agents.md`，记录 LangChain messages、LangGraph state、`create_agent` 和 `invoke(...)` 返回结构的区别
- 新增 `docs/realtime-protocols.md`，记录 Polling、SSE、WebSocket、fetch stream 的概念、区别、适用场景，以及 WorkPilot Agent 实时执行过程的推荐路线
- 新增 `docs/langgraph-interrupt-human-in-the-loop.md`，记录 LangGraph `interrupt` / `resume`、checkpointer、LangChain Human-in-the-Loop middleware 和人工确认流程的关系
- Phase 7.1 已完成 Agent 异步 run 后台执行器：`agent_runs` 支持状态、步骤、引用、错误、SSE token 和运行时间字段，`AgentRunMapper`、提交/状态响应模型、`AgentRunService` 和 `AgentRunController` 已接入；提交 run 时先抢占运行锁，再由后台线程调用 ai-service，并将状态推进为 `RUNNING -> COMPLETED / FAILED`
- Phase 7.2 已接入 SSE events 接口：`GET /api/agent/runs/{runId}/events?token=...` 使用短期 `sseToken` 鉴权，后端通过 `AgentRunEventHub` 转发后台执行事件，推送 `run_status`、`run_started`、`step`、`answer_delta`、`completed`、`failed` 和 `heartbeat`
- Phase 7.3 已完成前端接入并通过真实验证：Agent 工作台提交消息时调用 `POST /api/agent/runs` 创建 run，拿到 `runId` 和 `sseToken` 后通过 `EventSource` 订阅 events，实时更新运行状态、步骤和回答增量；SSE 断线时通过 `GET /api/agent/runs/{runId}` 轮询恢复终态
- Phase 7.4 已完成 ai-service / backend / frontend 回答流式输出链路：ai-service `/agent/chat/stream` 使用 LangGraph `stream_mode=["updates","custom"]`，最终回答节点内部调用 LangChain ChatModel `stream(...)` 并写出 `answer_delta`；backend `AgentClient.streamChat(...)` 代理事件；frontend 监听 `answer_delta` 并用缓冲层平滑渲染
- Phase 7.5 已完成历史会话展示：后端提供 `GET /api/agent/conversations/{conversationId}/runs?limit=50`，前端按会话展示历史问题、回答、状态、步骤、引用和异常信息
- Phase 7.6 已完成会话标题自动填充：Agent run 创建后会用用户首个问题补齐空标题，运行结束后前端刷新会话列表并展示可读标题
- Phase 7.7 已完成历史回答转工单：历史 run 建议人工介入时，前端可以基于历史问题和回答创建真实工单
- `AgentRunEventHub` 已增加单 run 最大缓存事件数配置，当前不继续扩展 EventHub 边界，后续重点回到功能增强
- Phase 8.1 已完成只读工单查询工具 `search_tickets`：
  - backend 新增内部 Agent 工具接口 `GET /api/internal/agent-tools/tickets/search`，使用 `X-Internal-Agent-Token` 鉴权
  - `TicketService.search(...)` 支持 `keyword`、`status`、`priority`、`limit`，并做状态、优先级和 limit 归一化
  - ai-service `search_tickets` 工具通过 backend 内部接口查询工单，不再直接连接 MySQL
  - `search_tickets` 已注册到 `AGENT_TOOLS`，可被 LLM `bind_tools(...)` 发现和调用
  - 前端真实联调已通过，可以看到 Agent 使用 `search_tickets` 的查询结果
  - 工单业务数据查询会在信息来源路由阶段跳过 RAG，`steps` 中会展示 `source_route=tool`、`tool_hint=search_tickets`、`retrieval_route=skip` 和跳过原因
- Phase 8.2 已完成联网搜索工具 `web_search`：
  - ai-service 新增 `web_search` 工具，使用 Tavily 查询外部互联网信息
  - 配置项包括 `WEB_SEARCH_ENABLED`、`WEB_SEARCH_PROVIDER`、`WEB_SEARCH_MAX_RESULTS` 和 `TAVILY_API_KEY`
  - 最新消息、新闻资讯、公开产品动态等问题会由信息来源路由优先走 `source_route=tool` 和 `tool_hint=web_search`
  - 用户已完成真实前端验证：联网搜索可以正常调用并生成回答
- Phase 8.3 已完成信息来源路由重构：
  - `decide_retrieval_node` 从单纯判断 `should_retrieve` 升级为判断 `source_route`
  - 当前支持 `rag`、`reuse_recent`、`tool`、`direct` 四类信息来源
  - 为兼容现有 LangGraph 结构，节点仍会映射出 `should_retrieve`、`retrieval_route` 和 `retrieval_reason`
  - `steps` 已新增 `source_route=...`，工具类问题会补充 `tool_hint=...`
- Phase 9.1 已完成 LangGraph interrupt/resume 人工确认链路：
  - ai-service 新增敏感工具 `create_ticket`，用于由 Agent 提议创建真实工单。
  - `human_approval_node` 会在模型请求调用敏感写工具时触发 `interrupt(...)`，返回待确认 payload。
  - `execute_approved_action_node` 根据 `approve / reject / edit` 决策通用执行或取消敏感工具，后续新增审批工具可以复用注册表配置。
  - ai-service 新增 `/agent/chat/resume/stream`，使用 `Command(resume=...)` 从同一 `conversation_id/thread_id` 的 checkpoint 继续执行。
  - backend 已透传 `human_interrupt` SSE 事件，并在等待确认时将 run 标记为 `WAITING_FOR_HUMAN`。
  - backend 新增 `POST /api/agent/runs/{runId}/resume`，用于提交人工确认结果并继续代理 ai-service resume stream。
  - 前端已展示人工确认卡片，支持确认、拒绝和编辑 JSON 后确认；三类操作均已通过真实联调并能继续返回最终结果。
  - `WAITING_FOR_HUMAN` 不长期占用会话运行锁，但会阻止同一会话提交新的 Agent run，避免覆盖未恢复的 LangGraph checkpoint。
- Phase 9.2 已新增工单状态更新工具 `update_ticket_status`：
  - backend 新增内部接口 `PATCH /api/internal/agent-tools/tickets/{id}/status`，复用 `TicketService.updateStatus(...)` 的状态流转规则。
  - ai-service 新增 `update_ticket_status` 工具，并注册到 `AGENT_TOOLS`。
  - 该工具采用工具内部 `interrupt(...)`，用于练习工具函数内暂停、前端确认后 resume、再继续执行同一工具调用。
  - `execute_tools_node` 已单独放行 `GraphInterrupt`，避免工具内部 `interrupt` 被普通异常处理吞掉。
  - `search_tickets`、`create_ticket`、`update_ticket_status` 的 backend 调用失败会返回结构化工具结果，让 LLM 继续基于 `ToolMessage` 生成最终回答。
- Agent 已使用 LangGraph 拆分检索路由、知识检索、prompt 准备、LLM 调用、工具执行、响应构建和 fallback 节点
- Agent 已基于 `conversation_id -> thread_id` 和可配置 memory/Redis checkpointer 支持短期多轮对话记忆
- AI 服务已增加 compact `conversation_history`、follow-up query rewrite 和 history-aware retrieval
- 前端已通过 `localStorage` 保存会话 ID，并支持创建新会话
- 已新增独立 `redis:8.2.6` checkpoint 服务，端口为 `6380`，开启 AOF 持久化
- AI 服务已增加 Redis checkpointer 依赖和配置项，默认仍使用 `CHECKPOINTER_PROVIDER=memory`
- AI 服务已增加 memory/Redis checkpointer factory；Redis 模式会在 FastAPI lifespan 中执行 `RedisSaver.setup()` 并在关闭时释放连接
- Redis checkpointer 已支持 7 天 TTL、读取续期、跨 Agent 初始化恢复和会话隔离；TTL 控制 checkpoint 相关 key 的保留时间，
  读取续期用于保持活跃会话不过期，它们不是单会话 checkpoint 数量上限；Redis 不可用时启动失败，不会静默降级
- ai-service `/health` 已暴露 `checkpointerReady`、上下文窗口配置和 RAG 最近片段复用开关，且不会泄漏 Redis URL 或密码
- AI 服务已接入长对话上下文窗口阶段一：`call_llm_node` 调用 LLM 前会裁剪 `messages`，保留 system prompt、当前用户问题、最近消息和尾部工具调用链；默认窗口为 `48` 条消息上限、最近 `32` 条消息和 `24000` 字符上限
- AI 服务已接入长对话摘要阶段二：`summarize_messages_node` 会将较早消息压缩进 `conversation_summary`，并用 `RemoveMessage` 删除 checkpoint 中被摘要覆盖的旧消息
- 阶段六会话安全主线已完成并通过真实联调：新增 `agent_conversations` 表，`agent_runs` 补充 `owner_username`，并新增后端实体、Mapper、启动时 schema initializer、`AgentConversationService`、会话创建/列表/删除接口、Agent chat 归属校验、ai-service checkpoint 删除接口和前端后端会话创建/选择/删除流程；登录后创建/选择会话、运行 Agent、删除会话和 checkpoint 清理均已通过联调
- 阶段 6.5 并发治理已完成并通过真实多标签页联调：`agent_conversations` 新增运行锁字段，启动时可为旧表补字段，Mapper 已提供抢锁和释放锁的原子 SQL；`AgentConversationService` 和 `AgentService.chat(...)` 已用运行锁包裹 ai-service 调用，同一会话并发运行或删除运行中会话会返回 `409 CONFLICT`；前端已接入冲突提示并在 Agent 运行中禁用会话切换、新建和删除
- AI 服务已增加结构化信息来源路由，无关问题、工具类问题和可复用最近知识片段的问题会跳过 Qdrant
- AI 服务已增加同一会话内最近知识片段复用：后续 RAG 追问会先判断上一轮 `recent_knowledge_context` 是否足够，足够时跳过 Qdrant 检索
- Agent 响应 `steps` 已包含 `source_route`、`tool_hint`、`retrieval_route`、`retrieval_reason`、`retrieval_query` 和 `retrieval_error`，便于前端联调路由和检索行为
- AI 服务已增加向量相似度阈值过滤、LLM rerank provider 和本地 model rerank provider；当前本地模型使用 `BAAI/bge-reranker-v2-m3`
- 新增 RAG 离线评估集和评估脚本；native hybrid + model rerank 最新评估为 `routeAccuracy=100%`、`finalExpectedDocumentHitRate=100%`、`finalExpectedHeadingHitRate=100%`、`finalExpectedKeywordsHitRate=76%`、`queryRewriteAccuracy=75%`、`rerankedButNoResultCases=0`
- 新增 `docs/rag.md` 和 `docs/langgraph.md`
- 后端统一异常响应
- 参数校验错误格式化
- 前端展示后端错误信息
- OpenAPI/Swagger 接口文档
- `.env`、`.env.example`、Docker Compose 和后端默认 MySQL 配置对齐
- AI Service runtime 参数已收敛到独立的 `ai-service/.env` 和 `ai-service/.env.example`
- 后端 AI Service 专用 `RestClient` 已固定使用 HTTP/1.1，避免 JDK HTTP Client 的 `h2c` Upgrade 导致 Uvicorn 收到空 body `422`
- 后端基础单元测试
- 操作审计日志表、写入服务、查询接口和前端页面
- 登录接口和 MVP 用户角色数据
- 前端登录页、当前用户展示和退出
- 前端刷新后通过 `localStorage` 恢复登录态
- `401` 会话失效时自动清理本地登录态
- 前端按角色控制页面入口和操作按钮
- 后端 `@RequireRole` 接口权限拦截
- Redis 会话缓存
- 登录成功后生成 `sessionId`，前端请求自动携带 `X-Session-Id`
- 后端从 Redis 会话恢复当前用户和角色
- 审计日志 actor 接入当前会话用户
- 后端目录调整为 `controller / service / mapper / pojo(dto/entity/vo)` 分层

## 下一步计划

### 1. 当前状态

- Agent、工单、会话、SSE 流式输出、历史记录和人工确认写操作已形成可用闭环。
- 知识库文档治理已完成第一版：多版本、active version、状态隔离、详情、差异、回滚、软删除和手动物理清理。
- RAG 主链路已完成第一轮增强：结构化 chunk、dense/sparse hybrid search、本地 reranker、离线评估。
- 文档格式增强已完成第一版：`.txt/.md/.pdf/.docx/.xlsx/.csv` 统一解析为 `ParsedDocumentBlock`，再进入同一套 chunk 和索引流程。
- 聊天附件已完成文本/文档、图片、音频、视频和图文混合 PDF 的本轮问答入口：`.txt/.md/.pdf/.docx/.xlsx/.csv` 会解析文本，其中 PDF 已支持按页混合判断，文本不足页会走 OCR，低文本页和显著图片页还会渲染成派生图片输入 Vision；`.png/.jpg/.jpeg/.webp` 会作为多模态图片输入并可通过 Tesseract OCR 补充图片文字，`.mp3/.wav/.m4a` 可通过 OpenAI-compatible ASR 转写为 transcript，`.mp4/.webm/.mov/.avi` 会抽音频做 ASR，并按视频全时长均匀抽取动态数量关键帧作为 Vision 图片输入，且均已完成端到端联调。附件默认只参与本轮问答；已生成的文档解析、OCR、ASR 文本会持久化，管理员可手动导入知识库。历史聊天中已支持图片附件内嵌展示、点击附件打开、PDF 浏览器预览和 DOCX 文本预览。
- 附件内容持久化阶段 A/B/C 已完成：`agent_run_attachments` 保存原始/派生附件资源，`agent_attachment_segments` 保存文档解析、OCR、ASR 等文本片段，`agent_attachment_knowledge_imports` 记录片段到知识文档版本的导入关系；前端历史附件详情弹层可展示持久化结果和真实导入状态，管理员可在确认表单中将整个附件、单个文本片段或多个文本片段导入为新的知识文档，或追加为已有知识文档的新版本；后端会拦截已导入片段的重复导入请求。
- Vision summary 持久化第一版已接入：backend 上传图片、PDF 页面派生图和视频关键帧时调用 ai-service `/attachments/vision-summary` 生成摘要，并保存为 `vision_summary` 附件片段。Image embedding 索引第一版已接入：ai-service 提供 `/embeddings/multimodal/image` 和 `/embeddings/multimodal/text`，backend 在附件持久化后把原始图片、PDF 页面派生图和视频关键帧写入独立 Qdrant collection，并提供文搜图调试接口；Agent 主链路已接入历史视觉资源召回，命中资源的视觉摘要会进入回答上下文，配置启用时还会把少量命中图片重新作为 `image_url` 发给 Vision LLM。

### 2. 下一步

1. 多模态知识库第一版已经跑通，下一步优先回到产品体验和管理能力收口，例如弱化前端 citations 展示、整理附件资源管理入口、按会话查看历史附件资源。
2. 如果继续增强多模态质量，可评估多图重传数量、基于 `vision_summary` 的 rerank、或文本知识片段与视觉资源的融合排序。
3. 视频、OCR、ASR 效果优化暂缓，后续按真实样例评估抽帧参数、PaddleOCR、云 OCR、Whisper 类模型或更强视觉/语音模型。

### 3. 暂缓

- category filter、权限感知检索、query decomposition、context compression、线上反馈闭环和生产级并发治理先不展开。

## 本地启动顺序

### 1. 启动基础设施

```powershell
docker compose up -d mysql redis redis-checkpoint minio qdrant
```

### 2. 启动后端

```powershell
cd backend
mvn spring-boot:run
```

后端接口文档：

```text
http://localhost:8080/api/swagger-ui/index.html
```

### 3. 启动 AI 服务

```powershell
cd ai-service
Copy-Item .env.example .env
conda activate agent-dev
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8001
```

### 4. 启动前端

```powershell
cd web
npm install
npm run dev
```

## 维护说明

这份文档用于记录项目整体理解和阶段性进展。后续每完成一个业务闭环、架构调整或重要功能，都应该同步更新本文档。

## 验证命令

后端：

```powershell
cd backend
mvn test
```

前端：

```powershell
cd web
npm run build
```
