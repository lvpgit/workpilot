# WorkPilot 交接记录

更新时间：2026-05-28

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
Tests run: 21, Failures: 0, Errors: 0
BUILD SUCCESS
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：替换 mock embedding，接入真实 embedding 模型。

目标：

```text
真实文档文本 -> 真实 embedding -> Qdrant -> 真实语义检索 -> Agent 引用/回答
```

建议实现顺序：

1. 选择 embedding provider，例如 OpenAI、Ollama、DashScope 或 Jina。
2. 新增真实 `EmbeddingService` 实现，并通过配置在 mock/real 之间切换。
3. 处理向量维度变更，必要时重建 Qdrant collection。
4. 重置 `knowledge_chunks.embedding_status` 并重新索引历史 chunk。
5. 为引用来源补充文档标题和内容预览。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md 和 PROJECT_OVERVIEW.md，然后继续做真实 embedding 接入方案。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。
