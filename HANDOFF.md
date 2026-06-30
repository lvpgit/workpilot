# WorkPilot 交接记录

更新时间：2026-06-29

## 当前项目位置

```text
D:\WorkSpace\agent-project\second-agent
```

## 项目定位

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。

当前主线：

```text
用户提问 -> Agent 分析 -> 工具/RAG/联网搜索 -> 敏感写操作人工确认 -> resume 继续执行 -> 运行记录落库 -> 工单状态流转 -> 后续人工处理和知识沉淀
```

## 2026-06-29 主要变更

- 知识库文档详情页和版本差异对比已完成：
  - backend 新增 `GET /api/knowledge/documents/{id}/detail`，一次返回主文档详情和版本历史。
  - backend 新增 `GET /api/knowledge/documents/{id}/versions/{versionId}/chunks`，可查看指定版本实际入库的 chunk 内容和索引状态。
  - backend 新增 `GET /api/knowledge/documents/{id}/versions/diff?baseVersionId=...&targetVersionId=...`，按版本切片对齐后返回 `ADDED / REMOVED / CHANGED / UNCHANGED` 汇总和差异预览。
  - 前端知识库页面的“详情 / 版本”面板已展示文档基础信息、版本列表、版本 chunk 内容和版本差异摘要。
  - backend 新增 `POST /api/knowledge/documents/{id}/versions/{versionId}/retry-index`，管理员可对 `INDEX_FAILED` 版本重试索引。
  - 前端版本列表已在索引失败版本上展示“重试索引”按钮，重试成功后刷新文档详情、版本历史和审计日志。
  - backend 新增 `GET /api/knowledge/documents/deleted`、`POST /api/knowledge/documents/{id}/purge` 和 `POST /api/knowledge/documents/{id}/versions/{versionId}/purge`。
  - 前端已新增已删除文档区域，支持管理员手动物理清理已软删除主文档；版本列表中 `DELETED` 版本也支持物理清理。
  - 物理清理会删除 MySQL 主文档/版本记录、`knowledge_chunks`、Qdrant points 和 MinIO 原文件，当前第一版只做手动点击，定时任务后续再升级。
- 当前判断：
  - 文档管理链路已具备基础治理、版本可视化、版本影响分析、索引失败恢复和手动物理清理能力；下一阶段转向知识库文档格式增强，再逐步进入聊天附件和多模态 Agent。

## 2026-06-27 主要变更

- 知识库文档管理版本治理闭环已完成并通过前端联调：
  - 新增 `knowledge_document_versions` 表，用于保存同一知识文档的历史版本。
  - `knowledge_documents` 新增 `active_version_id`、`updated_at`、`deleted_at`，主表保存当前激活版本和当前版本快照。
  - `knowledge_chunks` 新增 `document_version_id`，chunk 明确归属到某个文档版本。
  - 首次上传文档会创建主文档记录和 v1 版本；上传新版本通过 `POST /api/knowledge/documents/{id}/versions` 明确绑定原文档 ID。
  - 新版本索引成功后会自动激活：`knowledge_documents.active_version_id` 指向新版本，旧版本标记为 `ARCHIVED`。
  - Qdrant payload 新增 `documentVersionId`、`versionNo`、`isActiveVersion`、`documentStatus`、`versionStatus`。
  - ai-service dense / hybrid 检索均已增加 active version filter，只召回 `isActiveVersion=true`、`documentStatus=ACTIVE`、`versionStatus=INDEXED` 的片段。
  - 前端知识库列表已支持查看版本历史，展示版本号、状态、文件名、大小、创建时间、索引时间和错误信息。
  - 管理员可将历史 `INDEXED` / `ARCHIVED` 版本重新激活，后端会同步 MySQL 当前版本快照和 Qdrant active payload。
  - 管理员可软删除非当前激活版本；当前激活版本不允许直接删除。
  - 管理员可停用、启用或软删除主文档：停用会让该文档全部向量退出检索，启用会恢复当前激活版本，删除会软删主文档并将全部历史版本和 Qdrant payload 标记为 `DELETED`。
- 用户已完成联调验证：
  - 上传新版本后，旧版本会被标记为归档，新版本成为当前激活版本。
  - 版本历史、历史版本回滚、非激活版本软删除均可正常使用。
  - 主文档停用、启用、软删除均可正常使用，RAG 检索隔离符合预期。
- 当前判断：
  - 文档管理链路已从“单文档覆盖式索引”升级为“主文档 + 多版本 + active version + 文档状态治理”的企业知识库管理雏形。
  - 旧版本数据、chunk、Qdrant 向量和 MinIO 原文件默认保留；当前已补充手动物理清理入口，定时清理后续再升级。
  - RAG 默认检索已经具备文档状态和版本状态隔离能力，后续可继续扩展分类、权限、租户等 metadata filter。

## 2026-06-14 主要变更

- RAG 第一轮增强闭环已完成：
  - 标题/段落感知 chunker 已接入，chunk 元数据包含 `chunkType`、`sectionTitle`、`headingPath`、offset 和前后片段信息。
  - 索引阶段已由 backend 调用 ai-service `/embeddings/knowledge`，同时写入 dense vector 和 sparse vector。
  - Qdrant collection 使用 `workpilot_knowledge_chunks_hybrid`，正式检索链路使用 Qdrant native hybrid search。
  - 查询阶段由 ai-service 生成 dense/sparse query，使用 Qdrant `prefetch` + `FusionQuery(RRF)` 融合召回。
  - rerank 已新增 provider 分支：保留原 LLM rerank，同时接入 `BAAI/bge-reranker-v2-m3` 本地 model rerank。
  - model rerank 已改为按分数排序取 TopN，不再使用固定阈值过滤，避免不同 query 分数分布差异导致有效候选被清空。
- 最新 model rerank 评估结果：
  - `totalCases=30`
  - `routeAccuracy=100.00%`
  - `rawExpectedDocumentHitRate=100.00%`
  - `filteredExpectedDocumentHitRate=100.00%`
  - `finalExpectedDocumentHitRate=100.00%`
  - `finalExpectedHeadingHitRate=100.00%`
  - `finalExpectedKeywordsHitRate=76.00%`
  - `queryRewriteAccuracy=75.00%`
  - `falseRetrievalCases=0`
  - `filteredOutAllResultCases=0`
  - `rerankedButNoResultCases=0`
- 当前判断：
  - 本轮 RAG 升级链路已经覆盖切片、索引元数据、dense/sparse 索引、hybrid 检索和 model rerank。
  - 剩余 `finalExpectedKeywordsHitRate=76%` 更偏向评估口径、多意图问题和对比型问题的证据覆盖，不是 RAG 主链路不可用。
  - 下一阶段可从 query decomposition、metadata filter、权限感知检索、RAG 质量评估或线上反馈闭环中选择。

## 2026-06-12 主要变更

- RAG 增强主线进入 native hybrid search：
  - Qdrant 服务端已升级到 `qdrant/qdrant:v1.17.1`，Python `qdrant-client[fastembed]` 固定到 `1.17.1`。
  - 当前知识库 collection 为 `workpilot_knowledge_chunks_hybrid`。
  - backend 索引阶段通过 ai-service `/embeddings/knowledge` 获取 dense embedding 和 FastEmbed sparse embedding。
  - Qdrant point 已写入 named dense vector 和 named sparse vector，payload 继续保留文档、chunk、标题、文件名和预览相关信息。
  - ai-service 查询阶段会同时生成 dense/sparse query，使用 Qdrant `prefetch` + `FusionQuery(RRF)` 做 native hybrid 召回。
  - 用户已完成前后端联调：知识文档可重建为 dense/sparse 索引，Agent 问答可检索出相关片段并在前端展示引用。
- 新增 Qdrant hybrid smoke 脚本：
  - `ai-service/evaluation/smoke_qdrant_hybrid.py`
  - 已验证本地 dense 模型 `BAAI/bge-small-zh-v1.5` 和 sparse 模型 `Qdrant/bm25` 可以写入、查询并清理临时 collection。
- RAG 离线评估已扩充并完成全量文档运行；修正信息来源路由后的最新结果：
  - `totalCases=30`
  - `routeAccuracy=100.00%`
  - `rawExpectedDocumentHitRate=100.00%`
  - `filteredExpectedDocumentHitRate=100.00%`
  - `finalExpectedDocumentHitRate=100.00%`
  - `finalExpectedHeadingHitRate=100.00%`
  - `finalExpectedKeywordsHitRate=76.00%`
  - `queryRewriteAccuracy=75.00%`
  - `falseRetrievalCases=0`
  - `filteredOutAllResultCases=0`
  - `rerankedButNoResultCases=1`
- 已对两个明显误路由问题做小范围修正：
  - “公司网络外访问工作台”优先走企业知识库 RAG，避免被“网络外”误判为联网搜索。
  - “退款超过 24 小时仍处理中”优先走企业知识库 RAG，避免被误判为 direct。
  - 重新评估后路由准确率已恢复到 `100%`。

## 2026-06-08 主要变更

- 新增 Agent 工单状态更新工具 `update_ticket_status`：
  - ai-service 新增 `ai-service/app/tools/update_ticket_status.py`，并注册到 `AGENT_TOOLS`。
  - backend 新增内部接口 `PATCH /api/internal/agent-tools/tickets/{id}/status`，供 ai-service 通过 `X-Internal-Agent-Token` 调用。
  - 该工具用于修改工单状态，支持 `OPEN / IN_PROGRESS / RESOLVED / CLOSED`。
  - 该工具采用“工具内部 `interrupt(...)`”练习方式：LLM 生成普通 tool_call 后进入 `execute_tools_node`，工具函数内部触发人工确认，前端 approve / reject / edit 后 resume 回到同一 graph 继续执行。
  - 为支持工具内部 interrupt，`execute_tools_node` 已单独放行 `GraphInterrupt`，避免把 LangGraph 暂停信号当作普通工具异常吞掉。
  - `update_ticket_status`、`create_ticket`、`search_tickets` 的 backend 调用失败已改为结构化工具结果，避免普通业务失败直接阻断 Agent 后续回答。

## 2026-06-07 主要变更

- 新增 LangGraph interrupt/resume 人工确认写操作链路：
  - ai-service 新增敏感工具 `create_ticket`，通过 backend 内部接口创建真实工单。
  - `human_approval_node` 在敏感工具调用前触发 `interrupt(...)`，返回待确认 action、payload 和允许决策。
  - `execute_approved_action_node` 已做成通用节点，通过 `HUMAN_APPROVAL_TOOL_CONFIGS` 支持后续扩展更多需审批工具。
  - ai-service 新增 `/agent/chat/resume/stream`，使用 `Command(resume=...)` 从同一 LangGraph checkpoint 继续执行。
  - backend 已透传 `human_interrupt` SSE 事件，新增 `WAITING_FOR_HUMAN` run 状态，并新增 `POST /api/agent/runs/{runId}/resume`。
  - 前端已展示人工确认卡片，支持确认、拒绝、编辑 JSON 后确认。
  - 用户已完成真实联调：确认、拒绝、编辑三类操作均能恢复执行并返回最终结果。
- 并发语义已补充：`human_interrupt` 后会释放会话运行锁，但同一会话存在 `WAITING_FOR_HUMAN` run 时会拒绝新 Agent run，避免覆盖未恢复的 LangGraph checkpoint。
- 新增 Agent 历史会话展示：前端可以按会话查看历史 run，展示历史问题、回答、状态、步骤、引用和异常信息。
- 会话标题自动填充已接入：空标题会在运行后使用用户首个问题生成可读标题。
- 历史回答转工单已接入：历史 run 建议人工介入时，可以基于历史问题和回答创建真实工单。
- 新增 Agent 只读工单查询工具 `search_tickets`：
  - backend 提供内部接口 `GET /api/internal/agent-tools/tickets/search`。
  - ai-service 通过 `X-Internal-Agent-Token` 调用 backend，不直接连接 MySQL。
  - 工具支持 `keyword`、`status`、`priority`、`limit`。
  - 已注册到 `AGENT_TOOLS`，可被 LLM `bind_tools(...)` 发现和调用。
- `search_tickets` 前端真实联调已通过；工单业务数据查询现在会跳过 RAG，并在 `steps` 中展示 `retrieval_route=skip` 和跳过原因。
- 工具调用观测信息已接入：LangGraph 工具节点会把 `tool_call=...`、`tool_result_count=...` 写入 `steps`。
- 新增联网搜索工具 `web_search`：
  - ai-service 已接入 Tavily 搜索工具，并注册到 `AGENT_TOOLS`。
  - 工具支持 `query` 和 `max_results`，通过 `WEB_SEARCH_ENABLED`、`WEB_SEARCH_PROVIDER`、`WEB_SEARCH_MAX_RESULTS`、`TAVILY_API_KEY` 控制。
  - 联网搜索结果会以结构化工具结果进入 `ToolMessage`，再由 LLM 生成最终回答。
- `decide_retrieval_node` 已从单纯的“是否检索知识库”升级为信息来源路由：
  - `source_route=rag`：检索企业内部知识库。
  - `source_route=reuse_recent`：复用最近知识片段。
  - `source_route=tool`：交给工具，例如 `search_tickets` 或 `web_search`。
  - `source_route=direct`：普通闲聊或无需知识库/工具的问题直接回答。
  - `steps` 现在会展示 `source_route=...`，工具路由时还会展示 `tool_hint=...`。
- 用户已完成真实前端验证：普通工具调用、联网搜索、RAG 路由跳过和信息来源路由均可正常工作。
- 今日验证：
  - backend `mvn test` 通过。
  - backend 定向测试 `mvn -q "-Dtest=AgentClientTest,AgentRunServiceTest" test` 通过。
  - web `npm.cmd run build` 通过。
  - ai-service `conda run -n agent-dev python -m unittest discover -s tests -p "test_workflow.py"` 通过。
  - ai-service `conda run -n agent-dev python -m compileall app` 通过。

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
  - Qdrant 服务端当前为 `qdrant/qdrant:v1.17.1`
  - `ai-service/requirements.txt` 已将 Python `qdrant-client` 固定为 `1.17.1`，与当前 Qdrant 服务端版本保持一致
  - 如果本地 `agent-dev` 环境仍是旧版 `qdrant-client`，需要重装依赖后才能使用新版 Qdrant sparse vector / hybrid search API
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
- Phase 7 历史会话与前端体验增强：
  - `GET /api/agent/conversations/{conversationId}/runs?limit=50` 已用于查询指定会话历史 run。
  - 前端已展示历史问题、回答、状态、步骤、引用和异常信息。
  - 会话标题已支持自动填充：空标题会在运行后使用用户首个问题生成可读标题。
  - 历史 run 建议人工介入时，前端可以基于历史问题和回答创建真实工单。
  - `AgentRunEventHub` 已增加单 run 最大缓存事件数配置；EventHub 边界暂不继续扩展，当前重点转向功能增强。
- Phase 8 Agent 只读工具增强：
  - `search_tickets` 已完成第一版，支持 `keyword`、`status`、`priority`、`limit` 查询工单。
  - backend 已新增内部接口 `GET /api/internal/agent-tools/tickets/search`，通过 `X-Internal-Agent-Token` 鉴权。
  - ai-service `search_tickets` 工具已改为调用 backend 内部接口，不再直接连接 MySQL。
  - `search_tickets` 已注册到 `AGENT_TOOLS`，LLM 可以通过 `bind_tools(...)` 看到该工具。
  - `web_search` 已完成第一版，支持通过 Tavily 查询外部互联网信息，用于最新消息、新闻资讯和公开产品动态等问题。
  - 工具调用失败时会返回结构化错误，避免整个 Agent 直接进入通用 fallback。
  - 工单查询、联网搜索等工具类问题会在 `decide_retrieval_node` 阶段由信息来源路由判定为 `source_route=tool`，跳过 RAG 后进入工具选择阶段。
  - 前端 `steps` 会展示 `source_route`、`retrieval_route`、`retrieval_reason`、必要时展示 `tool_hint` 和工具观测信息。
  - `execute_tool_calls(...)` 保持返回 `ToolMessage`，兼容旧手写工具循环；`execute_tool_calls_with_observations(...)`
    供 LangGraph 节点同时返回 `ToolMessage` 和 `tool_observations`。
- Phase 9 Agent 人工确认写操作底座：
  - `create_ticket` 已作为第一个敏感写工具接入 ai-service。
  - backend 新增内部创建工单接口，ai-service 通过 `X-Internal-Agent-Token` 调用，不直接写 MySQL。
  - LangGraph 已接入 `human_approval_node` 和 `execute_approved_action_node`；`route_after_llm` 遇到需要人工确认的工具会进入审批节点。
  - `human_approval_node` 使用 `interrupt(...)` 暂停 graph，并把待确认 payload 作为 `human_interrupt` SSE 事件推给前端。
  - `execute_approved_action_node` 根据 `approve / reject / edit` 决策执行或取消工具，并把结果作为 `ToolMessage` 回传给 LLM。
  - ai-service 新增 `AgentResumeRequest` 和 `/agent/chat/resume/stream`，使用 `Command(resume=...)` 恢复同一 `thread_id`。
  - backend `AgentClient.streamResume(...)` 已代理 ai-service resume stream；`AgentRunService.resumeRun(...)` 会刷新 SSE token、清理旧事件缓存并继续转发后续事件。
  - `AgentRunEventHub.reset(runId)` 已用于 resume 前丢弃旧的 `human_interrupt` 缓存，避免前端重新订阅时收到旧中断事件。
  - `agent_runs.status` 运行态新增 `WAITING_FOR_HUMAN`；该状态会释放短时运行锁，但阻止同会话提交新 run。
  - 前端人工确认卡片已支持查看 payload、编辑 JSON、确认、拒绝，并在提交后继续订阅后续 SSE。
  - 用户已完成真实联调：同意、拒绝、编辑均能让 Agent 继续正确执行并返回结果。
- Phase 9.2 Agent 写工具扩展：
  - 新增 `update_ticket_status` 工具，通过 backend 内部接口修改工单状态。
  - 该工具采用工具内部 `interrupt(...)`，用于练习 LangGraph 在工具函数内暂停和 resume 的机制。
  - 工具内部 `interrupt` 触发的 `GraphInterrupt` 已在 `execute_tools_node` 中单独放行，交给 LangGraph runtime 生成 `__interrupt__`。
  - 该工具的确认、拒绝、编辑链路复用现有前端人工确认卡片和 backend resume 接口。
  - 工具调用 backend 失败时返回结构化失败结果，让 LLM 基于 `ToolMessage` 继续生成最终回答，而不是直接进入通用 fallback。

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

### LangGraph Interrupt 与人工确认

```text
docs/langgraph-interrupt-human-in-the-loop.md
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

当前最新完整测试状态：

```text
本轮 RAG 改造后，mvn -q -DskipTests compile 已通过。
mvn test 暂未全量通过，失败点在既有 TicketResponseServiceTest 签名未同步：
TicketService.search / TicketMapper.search 已新增 priority 等参数，但测试仍按旧参数调用。
该失败与 native hybrid RAG 改造无直接关系。
```

AI 服务：

```powershell
cd ai-service
conda run -n agent-dev python -m unittest discover -s tests
```

当前最新验证：

```text
python -m compileall ai-service\app 通过。
python -m unittest ai-service.tests.test_retrieval -v 通过。
decide_retrieval_node 定向路由验证通过：internal access -> rag，refund timeout -> rag，ticket query -> search_tickets，recent AI news -> web_search。
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议从“知识库支持更多文档格式”开始，再逐步进入真正的多模态 Agent。

当前完成情况：

1. 文档版本治理已完成：首次上传创建 v1，上传新版本创建递增版本号，索引成功后自动激活新版本并归档旧版本。
2. 前端已支持文档详情、版本历史、版本 chunk 查看、版本差异对比、索引失败重试、历史版本回滚、非激活版本软删除、主文档停用/启用/软删除，以及手动物理清理。
3. Qdrant payload 已带文档和版本治理字段，ai-service 检索只召回当前激活、文档状态为 `ACTIVE`、版本状态为 `INDEXED` 的片段。
4. RAG 第一轮增强仍保持完成状态：标题/段落感知 chunk、dense/sparse 索引、Qdrant native hybrid、model rerank 和评估链路均已跑通。
5. Agent 异步 run、SSE 流式输出、历史会话、工具调用、联网搜索、人工确认写操作和工单状态更新工具均已完成真实联调。

建议后续顺序：

1. 新增 `DocumentParser` 抽象，保留 `.txt/.md` 解析，并优先支持 `.pdf` / `.docx` 文本提取。
2. 解析后的文本继续复用现有 RAG 链路：标题/段落感知 chunk、embedding、Qdrant native hybrid、model rerank 和 Agent 引用展示。
3. 第二阶段再支持 `.xlsx/.csv` 表格文档，将 sheet、表头和行数据转换为结构化文本或表格 chunk。
4. 第三阶段再支持聊天附件，前端发送 `message + attachments[]`，backend 存 MinIO，ai-service 根据类型解析文本或调用 vision 模型。
5. 第四阶段再形成真正多模态 Agent 能力，例如截图报错分析、架构图理解、文件总结和表格异常分析。

暂缓项：

- 单独 category filter 和权限感知检索先暂缓，等业务分类和权限模型更稳定后再推进。
- Query decomposition、context compression、RAG 质量评估增强和线上反馈闭环。
- SSE token 刷新、`Last-Event-ID` 断线补发、生产网关配置和 heartbeat 策略。
- 全局 Agent 并发上限、单用户并发上限、队列和拒绝策略。
- 长耗时文档解析、embedding、Qdrant 批量索引等任务的独立异步化。
- 更完整的执行轨迹落库、审计回放和容量监控。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md、PROJECT_OVERVIEW.md、docs/rag.md、docs/api-contract.md 和 docs/roadmap.md，然后继续知识库 PDF / DOCX 文档格式增强。
```

如果继续人工确认主线，可以说：

```text
请先阅读 HANDOFF.md、PROJECT_OVERVIEW.md、docs/api-contract.md 和 docs/langgraph-interrupt-human-in-the-loop.md，然后继续扩展需要人工确认的 Agent 写操作工具。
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

当前接续状态：

1. 阶段 6.5 并发治理主线已完成并通过真实多标签页联调。
2. Phase 7 Agent 实时执行过程、SSE 流式输出、历史会话展示、会话标题自动填充和历史回答转工单均已完成。
3. 已新增 `docs/realtime-protocols.md`，用于记录 Polling、SSE、WebSocket、fetch stream 的概念、区别和适用场景；后续协议相关知识可以继续追加到该文档。
4. Phase 8 Agent 工具能力扩展中的 `search_tickets`、`web_search` 和信息来源路由已完成。
5. Phase 9 LangGraph interrupt/resume 人工确认写操作底座已完成；`create_ticket` 已通过确认、拒绝、编辑三类真实联调。
6. `update_ticket_status` 已作为工具内部 `interrupt` 样例接入，用于人工确认后修改工单状态。
