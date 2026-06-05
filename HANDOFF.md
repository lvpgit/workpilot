# WorkPilot 交接记录

更新时间：2026-06-05

## 当前项目位置

```text
D:\WorkSpace\agent-project\second-agent
```

## 项目定位

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。

当前主线：

```text
用户提问 -> Agent 分析 -> 运行记录落库 -> 一键创建工单 -> 工单状态流转 -> 后续人工处理和知识沉淀
```

## 当前已完成

### 项目骨架

- `web/`：Vue 3 + TypeScript + Vite
- `backend/`：Spring Boot 3 + Java 21 + MyBatis + MySQL
- `ai-service/`：FastAPI Agent/RAG 服务
- `infra/`：MySQL、Redis Session、Redis Checkpoint、MinIO、Qdrant
- `docs/`：架构、接口、路线图

### 第一阶段业务闭环

- Agent 对话接口
- 后端调用 AI 服务
- AI 服务不可用时后端 fallback
- Agent 运行记录写入 `agent_runs`
- 工单创建和列表
- 工单状态流转
- Agent 一键创建工单
- 知识库文档创建和列表
- 工单/知识库前端真实创建表单

### 工程基本功

- 统一异常响应：`ApiResponse.ok` / `ApiResponse.fail`
- 全局异常处理：`GlobalExceptionHandler`
- 参数校验错误格式化
- 前端展示后端返回的错误信息
- OpenAPI / Swagger
- 根目录 `.env`、`.env.example`、`docker-compose.yml`、`application.yml` 默认配置对齐
- AI Service 使用独立的 `ai-service/.env` 和 `ai-service/.env.example`
- 后端基础单元测试
- 操作审计日志：
  - `audit_logs` 表
  - `GET /api/audit/logs`
  - Agent、工单、知识库关键操作写日志
  - 前端“审计日志”页面
- MVP 登录：
  - `POST /api/auth/login`
  - 初始化用户：`admin/admin123`、`operator/operator123`、`viewer/viewer123`
  - 前端登录页、当前用户展示、退出
- 前端角色控制：
  - `ADMIN`：全部操作
  - `OPERATOR`：运行 Agent、创建/处理工单、查看知识库
  - `VIEWER`：查看数据和审计日志，不能创建或修改
- 后端接口权限：
  - `@RequireRole`
  - `RoleInterceptor`
  - `WebConfig`
  - 登录成功后后端生成 `sessionId`
  - Redis 保存 `sessionId -> 当前用户`
  - 前端请求自动携带 `X-Session-Id`
  - 后端从 Redis 会话恢复当前用户和角色
  - 审计日志 actor 从当前会话读取
- 前端登录态持久化：
  - 登录成功后将 `CurrentUser` 和 `sessionId` 保存到 `localStorage`
  - 页面刷新后自动恢复当前用户、请求头和初始数据
  - 后端返回 `401` 时清理本地登录态并提示重新登录
- 后端目录分层重构：
  - `controller/`：接口入口
  - `service/`：业务编排
  - `mapper/`：MyBatis 数据访问
  - `pojo/dto`、`pojo/entity`、`pojo/vo`：请求、实体、响应对象
  - `other/`：枚举和基础设施辅助类
- RAG 文档上传与解析 MVP：
  - `POST /api/knowledge/documents/upload`
  - 后端接入 MinIO，自动创建 `workpilot-knowledge` bucket
  - 前端知识库页面支持上传 `.txt` / `.md` 文件
  - 原始文件保存到 MinIO，文件名、对象 key、大小写入 `knowledge_documents`
  - `.txt` / `.md` 内容按 UTF-8 解析到 `content_text`
  - 上传后自动切分文本并写入 `knowledge_chunks`
  - 文档状态流转为 `CHUNKED`
- Embedding 与索引编排 MVP：
  - 新增 `EmbeddingService` 抽象和 `MockEmbeddingService`
  - `knowledge_chunks` 增加 `embedding_status`、`vector_id`、`indexed_at`
  - 新增 `KnowledgeIndexService`
  - 可读取 `PENDING` chunk，生成 mock embedding，标记 chunk 为 `INDEXED`
  - 文档索引完成后状态更新为 `INDEXED`
  - 上传流程已在切分后自动调用索引
- VectorStore 抽象 MVP：
  - 新增 `VectorStoreService`
  - `VectorStoreServiceImpl` 已接入官方 `io.qdrant:client`，通过 gRPC 连接 Qdrant
  - 首次写入时会检查并创建 Qdrant collection
  - point payload 包含 `documentId`、`documentTitle`、`fileName`、`chunkId`、`chunkIndex`、`content`、`charCount`
  - `KnowledgeIndexService` 已通过 `VectorStoreService.upsertKnowledgeChunk(...)` 获取 `vectorId`
  - 上传知识文档后自动执行切分、embedding、写入 Qdrant，并将文档状态更新为 `INDEXED`
- 知识检索服务 MVP：
  - 新增 `KnowledgeSearchService`
  - 输入问题文本后复用 `EmbeddingService` 生成查询向量
  - `VectorStoreService` 新增 `searchKnowledgeChunks(...)`
  - `VectorStoreServiceImpl` 已调用 Qdrant search 并返回相关 chunk、相似度和 payload 信息
- 知识检索调试接口：
  - `POST /api/knowledge/search`
  - 请求参数：`query`、可选 `limit`
  - 返回 Qdrant 命中的 chunk、相似度和 payload 信息
- Agent 接入知识检索：
  - 问答阶段固定由 ai-service 执行 RAG 检索
  - backend 调用 `/agent/chat` 时只传 `conversation_id` 和 `message`，不再传递知识片段
  - LangGraph 节点完成 query embedding、Qdrant 检索、过滤和 rerank
  - 如果检索命中 chunk，会返回带来源信息的 `knowledge://document/{documentId}/chunk/{chunkId}?...` 引用
  - 如果知识检索失败或无命中，保留 AI 服务原始 citations，避免 Agent 对话不可用
- Agent 知识上下文：
  - `knowledge_context` 只作为 ai-service 内部状态和检索结果使用，不再作为 `/agent/chat` 请求字段
  - ai-service 根据最终片段生成回答和 citations
- 前端引用来源展示：
  - Agent 工作台会解析 `knowledge://document/{documentId}/chunk/{chunkId} score={score}`
  - 知识库引用展示为卡片，显示文档 ID、chunk ID 和相似度
  - 非知识库引用保留原始文本展示
- 第三方客户端 Bean 配置收敛：
  - `MinioClient`、`QdrantClient`、AI 服务 `RestClient` 已统一在 `config/ThirdPartyClientConfig` 中声明
  - MinIO、Qdrant、AI 服务配置已通过 `@ConfigurationProperties` 收敛
  - `ObjectStorageService`、`VectorStoreServiceImpl`、`AgentClient` 不再直接构造第三方 SDK
- 真实 embedding 接入第一步：
  - 新增 `EmbeddingModelProperties`
  - 新增基于官方 `openai-java` SDK 的 `OpenAiEmbeddingService`
  - `MockEmbeddingService` 和 `OpenAiEmbeddingService` 已通过 `workpilot.embedding.provider` 条件切换
  - 新增 `embeddingClient` Bean
  - `application.yml` 默认仍使用 `mock`，真实服务通过环境变量开启
  - 真实 embedding 已启动测试通过，检索结果合理
- `.env` 自动加载：
  - 后端启动前会自动读取当前运行目录和上一级目录的 `.env`
  - `.env` 不覆盖已经存在的系统环境变量或 JVM system property
- 引用来源增强：
  - `KnowledgeSearchResult` 已补充文档标题和文件名
  - `KnowledgeSearchService` 会根据命中的 `documentId` 查询 `knowledge_documents` 并补齐来源信息
  - Agent citations 已从纯 ID 字符串升级为带 `score`、`title`、`fileName`、`preview` 的知识库 URI
  - 前端引用卡片会展示文档标题、文件名、片段 ID、相似度和片段预览
- ai-service 真实 LLM 接入：
  - 新增 `ai-service/requirements.txt`
  - `Config` 已改为通过 Pydantic Settings 固定加载 `ai-service/.env`
  - LLM 客户端通过 `get_llm_model()` 懒加载并缓存
  - 新增 `answer(message, knowledge_context)`，负责构造受约束的 RAG prompt 并调用 LLM
  - `workflow.py` 已优先返回真实 LLM 回答，调用异常时回退到最相关知识片段
  - 无知识命中时返回明确提示，不再返回 mock 引用
  - 新增 ai-service workflow 单元测试
- ai-service 可观测性：
  - `/health` 已返回 `llmProvider`、`llmModel`、`llmConfigured`、`llmFallbackCount`
  - LLM 客户端日志会记录 provider、model、知识片段数量、耗时和失败异常类型
  - 当前 Agent 节点保留完整 `messages` 调试日志，便于观察 prompt 与上下文裁剪；生产化前应再评估是否收敛或脱敏
  - fallback 次数为进程内计数，服务重启后会清零
  - 新增统一日志初始化，默认 `LOG_LEVEL=INFO`，业务 `logger.info(...)` 会输出到控制台
- ai-service RAG 检索迁移第一步：
  - 新增 `app/rag/embedding_client.py`，通过 LangChain embedding client 生成 query 向量
  - 新增 `app/rag/vector_store.py`，通过 Qdrant Python client 查询向量数据库
  - 新增 `app/rag/retrieval.py`，编排 query embedding 和 Qdrant search
  - 新增 `qdrant-client` 依赖和 RAG retrieval 单元测试
  - 已接入 `workflow.py`：由 ai-service 自行完成问答阶段检索
- Qdrant payload 来源信息：
  - 后端索引写入已补充 `documentTitle`、`fileName`
  - 新上传或重新索引的文档会携带可读来源信息
  - 旧索引需要重新上传文档或重建索引才能补齐 payload
- RAG 检索位置：
  - Agent 问答阶段已固定为 ai-service 检索
  - backend 已移除 `workpilot.rag.search-location` / `RAG_SEARCH_LOCATION` 和知识片段传递逻辑
  - `KnowledgeSearchService` 仍保留给知识检索调试接口和后端知识库能力
- ai-service RAG 健康状态：
  - `/health` 已补充 `qdrantUrl`、`qdrantCollection`、`ragTopK`
- Agent 工具调用基础设施：
  - 新增 LangChain `@tool` 工具 `get_current_time`
  - 新增工具白名单执行器 `app/agent/tool_executor.py`
  - LLM 已通过 `bind_tools(...)` 获取工具定义
  - LLM 返回 `tool_calls` 时会执行工具，并将 `ToolMessage` 回传给 LLM 生成最终回答
  - 当前最多执行一轮工具调用，避免循环失控
  - 工具调用不再依赖知识库命中：无知识片段时仍会调用 LLM，让模型有机会选择工具
  - 已使用“现在北京几点？”完成真实联调，`get_current_time` 可以正常触发
  - 新增 `docs/langchain-tool-calling.md`，记录手写工具调用循环的底层原理和 `create_agent` 的区别
- LangGraph Agent 工作流：
  - 新增 `AgentState`、节点函数和 `StateGraph` 编排
  - Graph 在服务启动时编译一次，请求时通过 `agent.invoke(...)` 执行
  - 当前节点：检索路由、知识检索、prompt 准备、LLM 调用、工具执行、响应构建、fallback
  - 使用条件边处理是否检索知识库、是否执行工具和异常降级
  - `messages` 使用 `add_messages` reducer，节点只返回新增消息
  - 已完成前端、后端和 ai-service 联调
- RAG 检索质量控制：
  - 新增结构化 LLM 检索路由，无关问题会跳过知识库
  - 同一会话最近知识片段足够回答当前追问时直接复用，不再重复查询 Qdrant
  - 新增向量相似度阈值过滤
  - 新增基于现有 LLM 的结构化 rerank，对 Qdrant 原始 TopK 候选精排
  - rerank 失败时降级为向量阈值过滤结果
  - `/health` 已暴露 RAG threshold 和 rerank 配置
- RAG 离线评估：
  - 新增 `ai-service/evaluation/rag_cases.json`
  - 新增 `ai-service/evaluation/evaluate_rag.py`
  - 当前评估集包含 25 条问题
  - 接入 query rewrite 后：路由准确率 `100%`，原始召回命中率 `100%`，向量阈值过滤后命中率 `78.95%`，最终命中率 `94.74%`
  - 新增 `docs/rag.md` 和 `docs/langgraph.md`
- 多轮对话短期记忆 MVP：
  - LangGraph 已接入可配置 memory/Redis checkpointer
  - `conversation_id` 已映射为 LangGraph `thread_id`
  - 新增 `reset_turn` 节点，每轮重置知识片段、引用、错误和工具轮数等单轮状态
  - `messages` 会跨请求保留，后续轮次只追加当前 user prompt，不重复写入 system prompt
  - 前端不再使用固定会话 ID，改为本地生成 UUID 并保存到 `localStorage`
  - Agent 工作台新增“新建会话”，用于清空当前上下文并切换到新 ID
  - memory provider 仅支持当前进程；Redis provider 支持跨 ai-service 重启恢复 State
  - 新增多轮消息复用、引用隔离和不同会话隔离测试
- 多轮 RAG query rewrite：
  - `AgentState` 已新增 `conversation_history` 和 `retrieval_query`
  - 精简历史使用带上限 reducer，默认只保留最近 5 轮问答
  - 新增 `record_conversation` 节点，响应和 fallback 都会记录当前轮问答
  - 检索路由已读取最近对话历史，可以识别依赖上下文的追问
  - 新增 `rewrite_retrieval_query_node`，支持将省略和指代追问改写为独立检索问题
  - rewrite 失败时会降级为当前用户原始问题
  - rewrite 节点已接入 LangGraph 检索边，embedding、Qdrant 和 rerank 使用改写后的 `retrieval_query`
  - 新增 `RAG_QUERY_REWRITE_ENABLED` 和 `RAG_QUERY_REWRITE_HISTORY_LIMIT`
  - `/health` 已暴露 query rewrite 开关和历史轮数
  - 离线评估已扩充到 25 条，包含 4 条多轮 rewrite 和 1 条多轮话题切换
  - 当前评估：路由准确率 `100%`，最终文档命中率 `94.74%`，query rewrite 准确率 `100%`
  - 已完成真实两轮联调：“临时权限怎么申请？” -> “最长可以申请几天？”
  - 第二轮检索问题成功改写为“临时权限最长可以申请几天？”，回答“不超过三十天”并返回知识库引用
  - AI 服务测试当前为 `65` 项通过
- 已知环境提示：
  - 本地 `qdrant-client==1.17.1` 与 Qdrant 服务端 `1.12.4` 版本跨度过大
  - 当前检索仍可运行，后续应升级 Qdrant 服务端或将 Python client 对齐到兼容版本

## 重要入口

### 项目总览

```text
PROJECT_OVERVIEW.md
```

### API 文档

后端启动后访问：

```text
http://localhost:8080/api/swagger-ui/index.html
```

### 接口约定

```text
docs/api-contract.md
```

### LangChain 工具调用原理

```text
docs/langchain-tool-calling.md
```

### RAG 检索链路与演进记录

```text
docs/rag.md
```

### LangGraph 工作流编排原理

```text
docs/langgraph.md
```

### LangGraph 记忆机制

```text
docs/langgraph-memory.md
```

### 实时通信协议

```text
docs/realtime-protocols.md
```

### 数据库初始化脚本

```text
infra/mysql/init/001_schema.sql
```

## 验证命令

后端：

```powershell
cd backend
mvn test
```

当前结果：

```text
Tests run: 52, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：规划并接入第二版 `answer_delta` 回答流式输出。

目标：

```text
用户点击运行 Agent
-> 后端创建 run 并校验会话归属
-> 同一会话运行锁继续保护 checkpoint 写入
-> 前端通过 SSE 实时看到 Agent 执行过程
-> 后续逐步接入 answer_delta，实现最终回答流式输出
```

建议实现顺序：

1. 已基于 `docs/realtime-protocols.md` 和 `docs/api-contract.md` 明确第一版协议：`POST /api/agent/runs` 创建任务，
   `GET /api/agent/runs/{runId}/events` 订阅 SSE，`GET /api/agent/runs/{runId}` 作为断线兜底。
2. 已完成 `agent_runs` 异步任务字段和响应模型底座：
   - `agent_runs` 新增 `steps_json`、`citations_json`、`ticket_suggested`、`error_message`、
     `sse_token`、`sse_token_expires_at`、`started_at`、`finished_at`、`updated_at`。
   - `AgentRun` 实体已补齐上述字段。
   - `AgentRunMapper` 已新增 `insertPending(...)`、`findOwnedById(...)`、`markRunning(...)`、
     `markCompleted(...)`、`markFailed(...)` 和 `refreshSseToken(...)`。
   - 已新增 `AgentRunSubmitResponse` 和 `AgentRunStatusResponse`。
   - `AgentSchemaInitializer` 已支持为旧 `agent_runs` 表补齐异步任务字段。
   - 已运行 backend `mvn test`：`Tests run: 43, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
3. 已接入 `AgentRunService` 和 `AgentRunController`：
   - `POST /api/agent/runs` 创建 `PENDING` run，返回 `runId` 和 `sseToken`。
   - `GET /api/agent/runs/{runId}` 查询当前用户自己的 run 状态。
   - 已接入后台任务执行器：提交 run 时先抢占运行锁，再把真正的 ai-service 调用交给后台线程。
   - 后台任务会将状态推进为 `PENDING -> RUNNING -> COMPLETED / FAILED`。
   - 成功时保存最终 answer、steps、citations、ticketSuggested。
   - 失败时保存 errorMessage。
   - 成功和失败都会释放同一会话运行锁。
   - 已补充 `AgentRunServiceTest` 和 `AgentRunControllerTest`。
   - 已运行 backend `mvn test`：`Tests run: 49, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
4. 已接入 SSE events 接口：
   - `GET /api/agent/runs/{runId}/events?token=...` 订阅 run 事件。
   - `AgentRunMapper.findBySseToken(...)` 根据 `runId + sseToken` 查询 run，用于原生 `EventSource` token 鉴权。
   - `AgentRunService.openRunEvents(...)` 返回 `SseEmitter`，通过独立 `agentRunSseTaskExecutor` 后台轮询 `agent_runs`。
   - 第一版事件包含 `run_status`、`run_started`、`step`、`completed`、`failed` 和 `heartbeat`。
   - 最终回答暂时在 `completed` 事件中一次性返回，不做 token 级 `answer_delta`。
   - 已运行 backend `mvn test`：`Tests run: 52, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
5. 已完成前端接入：
   - 提交消息时改用 `POST /api/agent/runs`。
   - 拿到 `runId` 和 `sseToken` 后创建 `new EventSource('/api/agent/runs/{runId}/events?token=...')`。
   - 监听 `run_status` 更新运行状态，监听 `step` 追加执行步骤，监听 `completed` 写入最终回答，监听 `failed` 展示错误。
   - SSE 断线或关闭时用 `GET /api/agent/runs/{runId}` 兜底恢复最终状态。
   - 运行中结果面板会展示 run 状态、runId、步骤增量；最终回答在 `completed` 事件后填入。
   - 已运行 web `npm run build`，结果为构建成功；本地 Vite dev server 已启动在 `http://127.0.0.1:5173`。
6. 已完成真实前端验证：
   - 用户已验证前端能够变化运行状态。
   - Agent 结束后前端会统一返回最终结果。
   - 第一版 SSE 执行过程可见链路已达到可继续演进的状态。
7. 下一步第二版接入 LLM token/chunk streaming，把最终回答拆成 `answer_delta` 推给前端。
8. 剩余风险先记录、后续升级：全局限流、用户级并发上限、生产级认证、SSE token 刷新、Nginx 流式配置和断线事件补发。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md、docs/roadmap.md 和 docs/realtime-protocols.md，然后继续规划或实现 Agent SSE 实时执行过程与流式输出。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。

## Redis Checkpointer 迁移进度

阶段一基础设施：

- 保留 `workpilot-redis` 作为后端登录 session Redis。
- 新增独立 `workpilot-redis-checkpoint` 服务，使用 `redis:8.2.6`。
- checkpoint Redis 使用宿主机端口 `6380`、独立密码和 `redis_checkpoint_data` 持久卷。
- checkpoint Redis 开启 AOF 持久化，并通过 `redis-cli ping` 健康检查。
- Redis Open Source 8 已集成 Search 与 JSON 能力，供后续 `langgraph-checkpoint-redis` 使用。
- 已完成本地验证：容器健康状态为 `healthy`，服务版本为 `8.2.6`，AOF 为 `yes`。
- 已完成本地验证：`JSON.SET`、`JSON.GET`、`FT.CREATE`、`FT.INFO` 和 `FT.SEARCH` 均可执行。
- 已完成本地验证：容器重启后 JSON 数据与 Search 索引仍可读取，临时验证数据已清理。

阶段二依赖与配置接入：

- 已增加 `langgraph-checkpoint-redis==0.4.1` 依赖。
- 已增加 `CHECKPOINTER_PROVIDER=memory|redis` 配置，默认仍为 `memory`。
- 已增加 `CHECKPOINT_REDIS_URL`、`CHECKPOINT_TTL_MINUTES` 和 `CHECKPOINT_REFRESH_ON_READ` 配置。
- 默认 TTL 为 `10080` 分钟，即 7 天；读取 checkpoint 时默认续期。
- `/health` 已暴露 `checkpointerProvider`、`checkpointTtlMinutes` 和 `checkpointRefreshOnRead`。
- `/health` 不暴露 Redis URL 或密码。
- 阶段二完成时尚未切换运行时 Saver；该工作已在阶段三完成。
- 已使用 `agent-dev` 环境运行 AI Service 全量单元测试：`Ran 57 tests`，结果为 `OK`。
- `agent-dev` 是共享环境，`pip check` 仍报告其他工具包的既有约束冲突；其中 `hello-agents 0.2.9`
  要求 `openai<2.0.0`，而当前 `langchain-openai 1.1.12` 会安装 `openai 2.40.0`。
  WorkPilot 测试已通过，但如果需要在同一环境运行 `hello-agents`，应单独处理环境隔离或版本约束。

阶段三运行时切换：

- 已新增 `app/agent/checkpointer_factory.py`，统一创建 memory 或 Redis checkpointer。
- Redis 模式会传入 7 天 TTL 和读取续期配置，应用自定义类型 allowlist，并执行 `RedisSaver.setup()`。
- `CHECKPOINT_TTL_MINUTES` 会作为 `default_ttl` 传给 Redis saver，控制 checkpoint、checkpoint write、
  latest pointer 等相关 Redis key 的默认过期时间；它是时间限制，不是每个会话的 checkpoint 数量限制。
- `CHECKPOINT_REFRESH_ON_READ=true` 会作为 `refresh_on_read` 传给 Redis saver，读取 checkpoint 时刷新被读取
  checkpoint 及相关 key 的 TTL，让活跃会话续期；未再读取的旧 checkpoint 仍会按各自 TTL 自然过期。
- FastAPI lifespan 会在服务启动时初始化 checkpointer 和重新编译 Graph，在服务关闭时释放 Redis 连接。
- Redis 配置错误或服务不可用时启动失败，不会静默降级到 `InMemorySaver`。
- `/health` 已新增 `checkpointerReady`，Redis URL 和密码仍不会暴露。
- 已修正 `/health` HTTP 响应类型声明遗漏 `float` 的问题，并增加 HTTP 层回归测试。
- 已使用 `agent-dev` 环境运行 AI Service 全量单元测试：`Ran 63 tests`，结果为 `OK`。
- 已完成真实 Redis 验收：同一 `conversation_id` 在 Agent 重新初始化后仍能恢复历史并完成 follow-up query rewrite。
- 已完成真实 Redis 验收：不同 `conversation_id` 之间状态隔离。
- 已完成真实 Redis 验收：checkpoint TTL 为 `604800` 秒；将最新 checkpoint TTL 改为 `60` 秒后，
  读取 checkpoint 会将 TTL 刷新回 `604800` 秒。
- 已完成真实 Redis 验收：Redis 不可用时抛出 `ConnectionError`，`checkpointerReady=false`。
- 默认 `CHECKPOINTER_PROVIDER=memory`，便于本地单元测试；部署或本地 Redis 联调时设置为 `redis`。
- AI Service runtime 参数统一写入 `ai-service/.env`，不再从根目录 `.env` 读取。
- 根目录 `.env` 只保留 Docker Compose 和后端所需变量；checkpoint Redis 容器密码和端口仍属于根目录基础设施配置。
- `Config` 使用基于 `app/config.py` 文件位置计算出的绝对路径加载 `ai-service/.env`，不再依赖进程启动目录。
- 已新增 `ai-service/.env.example`；修改该示例文件时，需要同步检查并更新本地 `ai-service/.env`。
- workflow 单元测试会显式切换到 memory provider，避免本地 `ai-service/.env` 使用 Redis 时导致测试依赖 Docker。
- 已使用 `agent-dev` 环境运行 AI Service 全量单元测试：`Ran 65 tests`，结果为 `OK`。
- 已从仓库根目录和 `ai-service` 目录分别验证配置加载结果，本地均读取到 `CHECKPOINTER_PROVIDER=redis`。
- 已通过 FastAPI lifespan 验证本地 `ai-service/.env` 生效：`checkpointerProvider=redis`、`checkpointerReady=true`。
- 已修复 backend 调用 ai-service 时的 HTTP 协议兼容问题：JDK HTTP Client 会对明文 HTTP 自动发起
  `h2c` Upgrade，Uvicorn 会先返回空 body `422`，随后记录 `Invalid HTTP request received`。
- backend 的 AI Service 专用 `RestClient` 已固定使用 HTTP/1.1，并显式发送 JSON `Content-Type`。
- 已增加后端回归测试：验证 `conversation_id` 请求体映射、JSON `Content-Type` 和不发送 `Upgrade: h2c`。
- 已完成真实端到端验证：backend 经 ai-service 返回正常回答、步骤和引用，不再进入后端兜底。

## 长对话上下文治理进度

阶段一：LLM 输入窗口裁剪已接入。

- 新增 `ai-service/app/agent/context_window.py`，负责构建发送给 LLM 的受控 `messages` 窗口。
- 裁剪时保留首条 system prompt、当前用户问题、最近消息和尾部工具调用链，避免产生孤立 `ToolMessage`。
- `call_llm_node` 已在调用模型前使用 `build_llm_context_window(...)`，checkpoint 中的 `messages` 状态不直接删除。
- 上下文窗口默认值已从 `10/5/1000` 调整为 `AGENT_CONTEXT_MAX_MESSAGES=48`、
  `AGENT_CONTEXT_RECENT_MESSAGES=32`、`AGENT_CONTEXT_MAX_CHARS=24000`；本地 `ai-service/.env`
  和 `ai-service/.env.example` 已同步。
- 日志已记录裁剪前后消息数、字符数和是否发生裁剪。
- 新增 `ai-service/tests/test_context_window.py`，并补充节点级与 workflow 长对话回归测试。
- 已修正无知识片段时的 prompt 策略：问候、自我介绍、用户偏好、询问“你是谁”等普通对话可以直接自然回应，
  不再因为没有知识库命中就统一回复“信息不足”。
- 已完成 prompt 分层：稳定行为规则放在 `SYSTEM_PROMPT`，`build_user_prompt(...)` 只构造本轮用户问题和知识片段状态，
  避免每轮 user message 重复系统规则。
- 当前保留 Agent 节点完整 `messages` 调试日志，便于前端联调时观察实际 prompt。
- 已新增同一会话内的最近知识片段复用：`decide_retrieval_node` 会同时判断是否需要检索以及上一轮
  `recent_knowledge_context` 是否足够回答当前问题；足够时跳过 Qdrant，直接复用已有片段。
- `retrieve_knowledge_node` 已收敛为只负责真实检索；进入该节点表示本轮确实需要新的 Qdrant 检索。
- `/agent/chat` 请求 schema 已移除 `knowledge_context`，backend `AgentClient` 不再向 ai-service 传递知识片段。
- backend 已移除 Agent 问答阶段的 `RAG_SEARCH_LOCATION` / `workpilot.rag.search-location` 切换逻辑。
- 新增配置 `RAG_CONTEXT_REUSE_ENABLED=true`，已同步到 `ai-service/.env.example` 和本地 `ai-service/.env`。
- Agent 响应 `steps` 已补充结构化检索观测字段：`retrieval_route=search|skip|reuse_recent`、
  `retrieval_reason=...`、`retrieval_query=...`，检索异常时会包含 `retrieval_error=...`。
- `/health` 已暴露上下文窗口和复用配置：`agentContextMaxMessages`、`agentContextRecentMessages`、
  `agentContextMaxChars`、`ragContextReuseEnabled`。
- 阶段二摘要策略已接入：
  - 新增 `summarize_messages_node`，工作流为 `prepare_prompt -> summarize_messages -> call_llm`。
  - 当 `messages` 超过 `AGENT_SUMMARY_TRIGGER_MESSAGES` 时，会调用 LLM 更新 `conversation_summary`。
  - 已使用 `RemoveMessage` 删除被摘要覆盖的旧消息，保留 system prompt 和最近 `AGENT_SUMMARY_KEEP_MESSAGES` 条消息。
  - `call_llm_node` 会在发送给 LLM 前临时插入“较早对话摘要”，不把摘要伪装成用户消息，也不写回 `messages`。
  - 摘要配置已同步到 `ai-service/.env.example` 和本地 `ai-service/.env`：
    `AGENT_SUMMARY_ENABLED`、`AGENT_SUMMARY_TRIGGER_MESSAGES`、`AGENT_SUMMARY_KEEP_MESSAGES`、`AGENT_SUMMARY_MAX_CHARS`。
  - `/health` 已暴露 `agentSummaryEnabled`、`agentSummaryTriggerMessages`、`agentSummaryKeepMessages`、`agentSummaryMaxChars`。
- 已补充最近知识片段复用的节点级与 workflow 回归测试，覆盖“足够则复用”和“不足则重新检索”。
- 已补充摘要节点和 workflow 回归测试，覆盖未达阈值不摘要、超过阈值生成摘要并删除旧消息、摘要失败跳过、LLM 调用前注入摘要。
- `docs/langgraph-memory.md` 已补充 checkpoint 保存时机说明：checkpointer 是 Graph 编译/应用启动时创建并复用的状态保存器，
  checkpoint 是执行过程中按 super-step 保存的状态快照；摘要只改变最新 State 和后续 checkpoint，不会回写修改旧 checkpoint。
- 已使用 `agent-dev` 环境运行 AI Service 全量单元测试：`Ran 86 tests`，结果为 `OK`。
- 已运行 backend `mvn test`：`Tests run: 24, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
- 阶段六会话安全主线已完成并通过真实联调：
  - 新增 `agent_conversations` 表，用于登记 `conversation_id`、`owner_username`、标题、状态和活跃时间。
  - `agent_runs` 已补充 `owner_username` 字段，后续用于按用户追踪 Agent 运行记录。
  - 后端已新增 `AgentConversation` 实体、`AgentConversationMapper` 和 `AgentSchemaInitializer`，
    启动时会确保会话表存在，并为已有 `agent_runs` 表补齐 `owner_username` 列。
  - 已完成 `AgentConversationService`：支持创建会话、查询当前用户 ACTIVE 会话、归属校验、更新活跃时间和软删除会话。
  - 已补充 `AgentConversationServiceTest`，覆盖创建、列表、归属校验、越权、touch 和软删除。
  - 已新增 `AgentConversationController`，提供 `POST /api/agent/conversations` 和 `GET /api/agent/conversations`。
  - 已新增 `AgentConversationResponse`，会话接口不向前端暴露 `owner_username`。
  - 已补充 `AgentConversationControllerTest`，覆盖创建和列表接口使用当前登录用户。
  - `AgentController.chat(...)` 已读取当前登录用户，并将 username 传给 `AgentService.chat(...)`。
  - `AgentService.chat(...)` 调用 ai-service 前会校验 `conversation_id` 属于当前登录用户；越权或已删除会话不会调用 ai-service。
  - `AgentService.chat(...)` 已写入 `agent_runs.owner_username`，并在调用成功后更新会话 `last_active_at`。
  - 已补充 `AgentControllerTest` 和 `AgentServiceTest`，覆盖 chat 传递当前用户、归属校验、owner 写入和越权拦截。
  - 已运行 backend `mvn test`：`Tests run: 35, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
  - 前端已切换为通过后端创建和选择 Agent 会话：登录后查询 `GET /api/agent/conversations`，无会话时自动调用
    `POST /api/agent/conversations` 创建默认会话。
  - 前端“新建会话”按钮已改为调用后端创建会话，不再自行生成可用的 `conversationId`。
  - 前端会话选择器会展示当前用户 ACTIVE 会话，`localStorage` 只保存当前选中的后端会话 ID。
  - 已运行 web `npm run build`，结果为构建成功；Vite dev server 已启动在 `http://localhost:5173`。
  - ai-service 已新增内部接口 `DELETE /agent/checkpoints/{conversation_id}`，用于删除指定会话对应的
    LangGraph checkpoint thread。
  - 已新增 `delete_agent_checkpoint(...)`，内部调用运行时 checkpointer 的 `delete_thread(...)`。
  - 已补充 ai-service main/workflow 测试，覆盖删除接口、调用 `delete_thread` 和 Redis provider 未初始化时的拒绝。
  - 已运行 ai-service 全量单元测试：`Ran 89 tests`，结果为 `OK`。
  - backend `AgentClient` 已新增 `deleteCheckpoint(conversationId)`，调用 ai-service
    `DELETE /agent/checkpoints/{conversation_id}`；调用失败时记录日志并返回 `false`。
  - backend `DELETE /api/agent/conversations/{conversationId}` 已接入：先校验当前用户会话归属，再软删除业务会话，
    随后尝试清理 ai-service checkpoint；checkpoint 清理失败不会回滚业务删除。
  - 已补充 backend 测试，覆盖 `AgentClient.deleteCheckpoint(...)`、Controller 删除接口、服务层删除时清理 checkpoint、
    以及 checkpoint 清理失败不阻断业务删除。
  - 已运行 backend `mvn test`：`Tests run: 38, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
  - 前端已新增“删除会话”入口，调用 `DELETE /api/agent/conversations/{conversationId}`。
  - 删除当前会话后，前端会刷新会话列表；有剩余会话则切换到最近会话，没有则自动创建新会话。
  - 已再次运行 web `npm run build`，结果为构建成功。
  - 已完成前后端真实联调：登录后可以自动创建/选择会话，运行 Agent 时会通过后端会话归属校验，
    `agent_runs.owner_username` 正常写入。
  - 已完成删除会话真实联调：业务会话软删除、ai-service checkpoint 清理、前端自动切换或新建会话均符合预期。

下一步：

1. 阶段 6.5 并发治理已完成服务端接入：
   - `agent_conversations` 已新增 `running`、`run_lock_token`、`run_lock_expires_at`、`running_started_at` 字段。
   - 启动时 schema initializer 会为旧表补齐上述字段。
   - `AgentConversationMapper` 已新增 `acquireRunLock(...)` 和 `releaseRunLock(...)` 原子更新方法。
   - `AgentConversationService` 已新增运行锁凭证、抢锁和释放锁方法；抢锁失败返回 `409 CONFLICT`。
   - `AgentService.chat(...)` 已用运行锁包裹 ai-service 调用，成功和异常都会在 `finally` 中释放锁。
   - 删除运行中的会话会返回 `409 CONFLICT`，避免运行请求继续写入已删除会话的 checkpoint。
   - 已运行 backend `mvn test`：`Tests run: 43, Failures: 0, Errors: 0, Skipped: 0`，结果为 `BUILD SUCCESS`。
   - 前端已接入 `409 CONFLICT` 提示，并在 Agent 运行中禁用会话切换、新建和删除。
   - 已运行 web `npm run build`，结果为构建成功；本地 dev server 首页返回 HTTP 200。
   - 已完成真实多标签页联调：同一会话同时发起两个 Agent 请求时，第二个请求会被后端运行锁拦截，
     前端会展示“当前会话正在处理中”提示。
2. 阶段 6.5 并发治理主线已完成，下一步进入 Phase 7 Agent 实时执行过程与流式输出。
3. 已新增 `docs/realtime-protocols.md`，用于记录 Polling、SSE、WebSocket、fetch stream 的概念、区别、
   适用场景，以及 WorkPilot Agent 实时执行过程和流式输出的推荐路线；后续协议相关知识可以继续追加到该文档。
4. 可选补充一份手工验收清单或端到端脚本，固化阶段六的创建、选择、聊天、删除、checkpoint 清理和并发锁流程。
