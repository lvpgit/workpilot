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
Tests run: 18, Failures: 0, Errors: 0
BUILD SUCCESS
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：Embedding 抽象和 Qdrant 写入。

目标：

```text
knowledge_chunks -> 生成 embedding -> 写入 Qdrant -> Agent 检索引用
```

建议实现顺序：

1. 定义 `EmbeddingService` 抽象，先提供 mock 实现。
2. 为 `knowledge_chunks` 增加向量化状态或索引状态字段。
3. 新增 `VectorStoreService`，封装 Qdrant collection 初始化和 upsert。
4. 将 chunk 向量写入 Qdrant，并把文档状态更新为 `INDEXED`。
5. 让 Agent mock 检索引用来源，为后续真实 RAG 做接口对齐。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md 和 PROJECT_OVERVIEW.md，然后继续做 Embedding 抽象和 Qdrant 写入。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。
