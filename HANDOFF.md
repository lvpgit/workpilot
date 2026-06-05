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
  - AI 服务测试当前为 `93` 项通过
- 已知环境提示：
  - Qdrant 服务端当前为 `qdrant/qdrant:v1.12.4`
  - `ai-service/requirements.txt` 已将 Python `qdrant-client` 固定为 `1.12.1`，避免新环境自动安装到 `1.17.x` 后出现兼容性 warning
  - 如果本地 `agent-dev` 环境已经安装了 `qdrant-client==1.17.1`，需要手动降级或重装依赖后 warning 才会消失
- Phase 7 Agent 实时执行过程与回答流式输出：
  - `POST /api/agent/runs` 已作为前端 Agent 主入口，创建异步 run、校验会话归属并抢占运行锁。
  - `GET /api/agent/runs/{runId}/events?token=...` 已通过 `SseEmitter` 向前端推送事件。
  - 后端已新增 `AgentRunEventHub`，后台任务执行器可以直接推送 `run_status`、`run_started`、`step`、`answer_delta`、`completed`、`failed` 等事件给 SSE 连接。
  - backend `AgentClient.streamChat(...)` 已代理 ai-service `/agent/chat/stream`，解析上游 SSE 并转发给 `AgentRunService`。
  - ai-service `/agent/chat/stream` 已接入 LangGraph streaming：当前使用同步 `agent.stream(...)` 和 `stream_mode=["updates", "custom"]`。
  - `call_llm_node` 在流式运行时调用 `llm_with_tools.stream(...)`，通过 `get_stream_writer()` 写出 `answer_delta`，并聚合 chunk 生成最终 `AIMessage`。
  - 当前没有直接使用全局 `stream_mode="messages"` 透传 LLM chunk，避免检索路由、追问改写、摘要、rerank 等内部结构化输出被推给前端或触发 Pydantic serializer warning。
  - 前端已监听 `answer_delta` 并增加回答缓冲渲染层，将不均匀到达的 chunk 平滑显示。
  - 用户已完成真实前端验证：状态变化、步骤展示、最终回答流式输出均有效。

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
Tests run: 53, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

AI 服务：

```powershell
cd ai-service
conda run -n agent-dev python -m unittest discover -s tests
```

当前结果：

```text
Ran 93 tests
OK
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：Phase 7 流式链路稳定性和生产化边界。

目标：

```text
用户点击运行 Agent
-> 后端创建 run 并校验会话归属
-> 同一会话运行锁继续保护 checkpoint 写入
-> 前端通过 SSE 实时看到 Agent 执行过程
-> 前端通过 answer_delta 实时看到最终回答流式输出
-> run 完成后仍以 completed / agent_runs 完整结果保证最终一致性
```

当前完成情况：

1. 异步 run 主入口已完成：`POST /api/agent/runs` 创建 `PENDING` run，返回 `runId` 和 `sseToken`。
2. 后台任务执行器已完成：提交 run 时先抢占运行锁，再调用 ai-service，并把状态推进为 `RUNNING -> COMPLETED / FAILED`。
3. SSE events 接口已完成：`GET /api/agent/runs/{runId}/events?token=...` 使用短期 token 订阅事件。
4. 后端事件桥接已完成：`AgentRunEventHub` 将后台执行器产生的事件推给当前 SSE 连接，并缓存少量近期事件。
5. ai-service 流式接口已完成：`/agent/chat/stream` 输出 `step`、`answer_delta`、`completed`、`failed` 等 SSE 事件。
6. LLM 回答流式已完成：`call_llm_node` 在流式运行时调用 `llm_with_tools.stream(...)`，并通过 `custom` 写出 `answer_delta`。
7. 前端流式展示已完成：`EventSource` 监听 `answer_delta`，前端缓冲层平滑渲染回答。
8. 已完成真实前端验证：运行状态、步骤变化和回答流式输出均有效。

建议后续顺序：

1. 补 SSE 稳定性：明确 EventHub 缓存上限、run 完成后事件清理策略、SSE 超时和 heartbeat 行为。
2. 补断线恢复：评估是否实现 `Last-Event-ID` 事件补发；如果暂不实现，要在前端继续保留 `GET /api/agent/runs/{runId}` 兜底。
3. 补容量治理：增加全局 Agent 并发上限、单用户并发上限和队列/拒绝策略，避免多用户同时请求压垮 LLM、Qdrant、Redis 或数据库。
4. 补生产部署配置：记录 Nginx/网关对 SSE 的 `proxy_buffering off`、超时、连接数和心跳配置要求。
5. 补执行轨迹落库：当前 `answer_delta` 只用于实时展示，后续可以把更细粒度节点事件做审计、回放或历史展示。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md、docs/roadmap.md、docs/realtime-protocols.md 和 docs/langchain-langgraph-streaming.md，然后继续规划 Agent SSE 稳定性、断线恢复和容量治理。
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
