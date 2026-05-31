# WorkPilot 交接记录

更新时间：2026-05-31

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
- `ai-service/`：FastAPI mock Agent 服务
- `infra/`：MySQL、Redis、MinIO、Qdrant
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
- `.env`、`.env.example`、`docker-compose.yml`、`application.yml` 默认配置对齐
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
  - point payload 包含 `documentId`、`chunkId`、`chunkIndex`、`content`、`charCount`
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
  - `AgentService.chat(...)` 会先调用 AI 服务，再用用户消息检索知识库
  - 如果检索命中 chunk，会把命中结果转成 `knowledge://document/{documentId}/chunk/{chunkId} score={score}` 引用
  - 如果知识检索失败或无命中，保留 AI 服务原始 citations，避免 Agent 对话不可用
- Agent 知识上下文传递：
  - `AgentService.chat(...)` 现在会先检索知识库，再调用 ai-service
  - `AgentClient` 调用 `/agent/chat` 时会传递 `knowledge_context`
  - ai-service mock workflow 已根据最相关 chunk 生成回答，并返回对应 citations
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
  - `Config` 已改为通过 Pydantic Settings 加载 `.env`
  - LLM 客户端通过 `get_llm_model()` 懒加载并缓存
  - 新增 `answer(message, knowledge_context)`，负责构造受约束的 RAG prompt 并调用 LLM
  - `workflow.py` 已优先返回真实 LLM 回答，调用异常时回退到最相关知识片段
  - 无知识命中时返回明确提示，不再返回 mock 引用
  - 新增 ai-service workflow 单元测试
- ai-service 可观测性：
  - `/health` 已返回 `llmProvider`、`llmModel`、`llmConfigured`、`llmFallbackCount`
  - LLM 调用日志会记录 provider、model、知识片段数量、耗时和失败异常类型
  - 日志不记录 API key、完整 prompt 或完整知识片段
  - fallback 次数为进程内计数，服务重启后会清零
  - 新增统一日志初始化，默认 `LOG_LEVEL=INFO`，业务 `logger.info(...)` 会输出到控制台
- ai-service RAG 检索迁移第一步：
  - 新增 `app/rag/embedding_client.py`，通过 LangChain embedding client 生成 query 向量
  - 新增 `app/rag/vector_store.py`，通过 Qdrant Python client 查询向量数据库
  - 新增 `app/rag/retrieval.py`，编排 query embedding 和 Qdrant search
  - 新增 `qdrant-client` 依赖和 RAG retrieval 单元测试
  - 已接入 `workflow.py`：backend 传入 `knowledge_context` 时优先使用，未传时由 ai-service 自行检索
- Qdrant payload 来源信息：
  - 后端索引写入已补充 `documentTitle`、`fileName`
  - 新上传或重新索引的文档会携带可读来源信息
  - 旧索引需要重新上传文档或重建索引才能补齐 payload
- RAG 检索位置配置开关：
  - 新增 `workpilot.rag.search-location`
  - 环境变量：`RAG_SEARCH_LOCATION=backend|ai-service`
  - 已完成两种模式联调，结果一致
  - 默认已切换为 `ai-service`
  - `ai-service` 模式下 backend 不再执行 Java 检索，只将用户问题交给 ai-service 自行检索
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
  - backend 已携带知识片段时直接复用，不再重复查询 Qdrant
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
- 进程内多轮对话记忆 MVP：
  - LangGraph 已接入 `InMemorySaver`
  - `conversation_id` 已映射为 LangGraph `thread_id`
  - 新增 `reset_turn` 节点，每轮重置知识片段、引用、错误和工具轮数等单轮状态
  - `messages` 会跨请求保留，后续轮次只追加当前 user prompt，不重复写入 system prompt
  - 前端不再使用固定会话 ID，改为本地生成 UUID 并保存到 `localStorage`
  - Agent 工作台新增“新建会话”，用于清空当前上下文并切换到新 ID
  - 当前记忆仅保存在 ai-service 进程内，服务重启后会丢失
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
  - AI 服务测试当前为 `57` 项通过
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
Tests run: 22, Failures: 0, Errors: 0
BUILD SUCCESS
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：完善多轮对话记忆和 Agent 状态持久化。

目标：

```text
真实文档文本 -> 真实 embedding -> Qdrant -> 真实语义检索 -> Agent 引用/回答
```

建议实现顺序：

1. 将 `InMemorySaver` 替换为 Redis checkpointer，并增加会话 TTL。
2. 为长对话增加消息数量或 Token 上限，并评估会话摘要策略。
3. 扩充 RAG 评估集，并将通用 LLM rerank 替换为专用 rerank 模型。
4. 后续根据业务需要新增联网搜索、工单查询等工具。
5. 写操作工具再增加权限、审计和人工确认策略。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md、docs/rag.md 和 docs/langgraph.md，然后继续做多轮对话记忆方案。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。
