# WorkPilot

面向企业内部知识查询与工单协作的 AI 助手。用户可以在同一段对话里查阅制度、追问附件细节，再把需要处理的问题转成工单。涉及创建工单或修改状态时，Agent 会暂停，等待用户确认、编辑或拒绝。

例如，上传权限申请指南后，可以先问“申请生产环境权限需要谁审批？”，再说“帮我创建一张权限申请工单”。用户可以在提交前修改工单内容，确认后继续执行。

## 核心功能

- **会话与任务**：异步执行 Agent 任务，限制同一会话并发运行，通过 SSE 推送执行步骤和增量回答。支持历史会话、上下文裁剪和历史消息摘要。
- **工具与人工审核**：支持工单查询、创建、状态更新和可选的联网搜索。写操作通过 LangGraph 的 `interrupt` / `resume` 暂停与恢复。
- **工单协作**：支持指派、转派和处理历史，处理人变更后通过站内信通知新处理人。通过版本检查防止覆盖他人变更，通过请求号和审批号防止重试重复写入。
- **知识库**：支持 TXT、Markdown、PDF、DOCX、XLSX 和 CSV。按文档结构切分，保留历史版本，支持版本切换、回滚与索引重试。检索仅使用当前生效版本。
- **混合检索**：结合稠密向量与 BM25 稀疏召回，由 Qdrant 使用 RRF 融合排名，再通过 LLM 或本地 BGE Reranker 精排。
- **多模态附件**：支持图片理解、OCR、音频转写和视频均匀抽帧。使用 Jina CLIP v2 为图片、PDF 页面图和视频帧建立索引，可用自然语言在当前会话中找图，按需取回图片交给视觉模型分析。

## 系统组成

| 模块 | 技术 | 职责 |
| --- | --- | --- |
| [Web 前端](web/) | Vue 3、TypeScript、Vite | 对话、附件预览、人工审核、知识库与工单管理 |
| [业务后端](backend/) | Java 21、Spring Boot、MyBatis | 登录与权限、任务调度、SSE、文件管理与业务写入 |
| [AI 服务](ai-service/) | Python、FastAPI、LangGraph、LangChain | 对话状态、检索路由、模型调用与工具编排 |
| [基础设施](docker-compose.yml) | MySQL、Redis、MinIO、Qdrant | 业务数据、登录会话与可选的图状态持久化、对象存储、向量检索 |

前端向后端提交任务，获得 `runId` 后订阅事件流。后端在后台调用 AI 服务，将执行进度和回答增量转发给前端，并将最终结果写入 MySQL。AI 服务通过后端接口访问工单和附件。

## 本地运行

准备 Docker Compose、JDK 21、Maven、Python 3.11 或 3.12 和 Node.js 20。以下命令使用 PowerShell，从仓库根目录执行。Docker Compose 只启动基础设施，三个应用需要分别启动。

### 1. 配置环境变量

首次运行时，从示例创建本地配置。已有配置请勿覆盖。

```powershell
Copy-Item .env.example .env
Copy-Item ai-service/.env.example ai-service/.env
```

- [根目录配置](.env.example) 供 Docker Compose 和业务后端读取；[AI 服务配置](ai-service/.env.example) 供 FastAPI 读取。
- 在 `ai-service/.env` 中填写 `OPENAI_API_KEY`，确保所选服务支持配置的对话和文本向量模型。
- 在根目录 `.env` 填写 `MYSQL_USER`、`MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD`、`REDIS_PASSWORD`、`CHECKPOINT_REDIS_PASSWORD`、`MINIO_ROOT_USER` 和 `MINIO_ROOT_PASSWORD`。各服务使用不同的随机密码。运行 `docker compose config --quiet` 检查配置，不要分享展开后的配置。
- 两份配置的 `AGENT_TOOL_INTERNAL_TOKEN` 必须是同一个随机令牌，`QDRANT_COLLECTION` 也要一致。离线评测使用的 `DB_USER`、`DB_PASSWORD` 对应 MySQL 应用账号。启用 Redis 会话存储时，在 `CHECKPOINT_REDIS_URL` 中使用独立的 Checkpoint 密码，特殊字符需做 URL 编码。
- 真实凭据只写在本地 `.env` 或注入环境变量，不要提交到仓库。若用过旧版示例密码或令牌，请先在对应服务中更换，再同步两份本地配置。只修改 `.env` 不会更新已有 MySQL 数据卷里的密码。

### 2. 启动基础设施

```powershell
docker compose up -d
docker compose ps
```

**新数据库：** Docker 在首次创建 MySQL 数据卷时按顺序执行 [001 至 008](infra/mysql/init) 初始化脚本。启动应用前请确认 MySQL 和 Redis 已就绪。

**已有数据库：** 已有数据卷不会自动升级。先备份并暂停写入，确认当前库已有 `users`、`tickets`、`audit_logs` 和带 `owner_username` 的 `agent_runs`，再用支持 `DELIMITER` 的 MySQL 客户端运行以下脚本（示例从项目根目录连接，需建表、改表和创建、执行、删除存储过程的权限）。按顺序补齐尚未执行的迁移，已完成 007 的库只需执行 [008](infra/mysql/init/008_ticket_notifications.sql)。不要重跑 001 或删除数据卷。

```sql
SELECT DATABASE();
SOURCE infra/mysql/init/002_ticket_access.sql
SOURCE infra/mysql/init/003_ticket_audit.sql
SOURCE infra/mysql/init/004_ticket_collaboration.sql
SOURCE infra/mysql/init/005_actor_display_names.sql
SOURCE infra/mysql/init/006_ticket_version.sql
SOURCE infra/mysql/init/007_ticket_idempotency.sql
SOURCE infra/mysql/init/008_ticket_notifications.sql
SOURCE infra/mysql/checks/002_ticket_access.sql
```

核对版本记录、角色映射和未匹配数量。后端从 `user_roles` 读取角色，不再依据 `users.role_code` 授权。迁移不推断部门或历史工单创建人。[跨部门工单样例](infra/mysql/test/ticket_access_fixture.sql)只用于独立的 `workpilot_test` 库。

工单页支持指派、转派和查看处理历史。处理人只能在本部门内指派，管理员可跨部门转派。候选人须有查看和修改工单状态的权限。未配置部门时，只有具有全局权限的账号可以接手无部门工单。迁移不会自动给账号分配部门。

**站内信：** 升级后发生的指派和转派会通知新处理人，不补发历史记录。后端每轮投递结束后等待 5 秒再扫描，网页在可见时每 20 秒刷新未读数。点击通知可定位到工单处理历史。

网页修改状态、指派或转派时必须提交查询得到的 `version`。工单已被修改时，后端返回 `409`，页面刷新列表，不自动重试。升级后请重启后端并刷新网页。

**工单写接口：** 网页创建、指派和状态修改须传 `Idempotency-Key` 请求头（1 至 64 位字母、数字、下划线或短横线）。同一次操作重试沿用原值，新操作换号。Agent 恢复接口须回传 `human_interrupt` 事件中的 `approvalId`。更新后端后请刷新网页。

**可选：本地演示工单协作。** 仅在本地开发库完成 008 后，用 MySQL 客户端执行 `SOURCE infra/mysql/demo/ticket_collaboration.sql`。该[演示脚本](infra/mysql/demo/ticket_collaboration.sql)将未分配部门的 `operator`、`viewer` 分别加入运维部、财务部，并新增处理人 `ops_demo`、`finance_demo`。它只替换演示账号的默认显示名，不改已有密码或历史工单。新处理人可被指派；需要登录时按下一节设置密码。

### 3. 初始化或迁移登录密码

首次使用新库或从旧版升级时，先停止业务后端，核对根目录 `.env` 中的数据库连接。从项目根目录在本机交互终端运行：

```powershell
mvn -f backend/pom.xml package
java -jar backend/target/backend-0.1.0-SNAPSHOT.jar --setup-passwords
```

- **新库**：依次为 `admin`、`operator`、`viewer` 以及可选的演示处理人输入并确认密码（至少 12 个字符）。直接回车跳过该账号，未设置密码时不能登录，可重新执行命令补设。
- **旧库**：将旧明文密码转为 Argon2id 哈希，原密码仍可登录。已迁移的账号会跳过。不要再通过 SQL 写入或查询明文密码；完成迁移后不要启动旧版后端。
- 命令完成后自动退出，正常启动不会执行密码迁移。升级前的 Redis 登录会话失效，需重新登录。

### 4. 分别启动三个服务

首次使用时在仓库根目录准备 Python 环境。已有安装过 AI 服务依赖的环境可跳过。

```powershell
python -m venv ai-service/.venv
.\ai-service\.venv\Scripts\python.exe -m pip install -r ai-service/requirements.txt
```

**终端一：AI 服务**（监听 `ai-service/app` 下的 Python 源码）

```powershell
.\ai-service\.venv\Scripts\python.exe dev.py ai
```

**终端二：业务后端**（监听 `backend/src/main`，编译成功后由 Spring Boot DevTools 重启）

```powershell
.\ai-service\.venv\Scripts\python.exe dev.py backend
```

已在各终端激活虚拟环境时，可直接运行 `python dev.py ai` 和 `python dev.py backend`。两个入口都支持 `--port`。修改依赖、环境变量或删除及重命名 Java 类后，建议重新启动对应服务，必要时先在后端执行 `mvn clean`。重载可能中断正在执行的请求和 SSE 连接。

不需要自动重载时，在 `ai-service/` 运行 `python -m uvicorn app.main:app --port 8001`，在 `backend/` 运行 `mvn spring-boot:run`。

**终端三：Web 前端**

```powershell
cd web
npm ci
npm run dev
```

打开 [WorkPilot](http://localhost:5173)，使用本地账号登录。可先上传一份 Markdown 文档，待索引完成后在新对话中提问。

登录后可携带 `X-Session-Id` 调用 `GET /api/auth/me` 查看账号、有效部门、全部角色和权限码。登录响应中的 `roleCode` 只用于兼容旧前端。停用账号后，下一次受保护的请求会被拒绝。

网页和 Agent 工单工具共用授权规则。默认情况下，查看者只能看本人创建或分配给自己的工单；处理人还可以查看、处理本部门负责的工单，未分配有效部门时不能创建或修改；管理员可管理全部工单。Agent 工具还需本次运行的短期委托，写操作需人工确认。确认期间工单被修改时，旧审批不会覆盖新内容；编辑工单编号需重新确认。升级时请同时更新 backend、ai-service 和网页。

- [业务后端 Swagger UI](http://localhost:8080/api/swagger-ui/index.html)
- [AI 服务 API 文档](http://localhost:8001/docs) · [健康检查](http://localhost:8001/health)

## 可选配置

| 功能 | 配置与依赖 |
| --- | --- |
| 会话状态持久化 | AI 服务默认使用内存。设置 `CHECKPOINTER_PROVIDER=redis`，并将 `CHECKPOINT_REDIS_URL` 指向独立的 Redis Checkpoint 实例（默认端口 6380）。 |
| 本地重排序 | 示例默认使用 LLM。设置 `RAG_RERANK_PROVIDER=model`，使用 `RAG_RERANK_MODEL` 或指定本地 `RAG_RERANK_MODEL_PATH`。 |
| 历史图片检索 | 首次使用可能下载模型。仅测试文本时，可在两份配置中关闭 `MULTIMODAL_EMBEDDING_ENABLED`，并在 AI 服务中关闭 `MULTIMODAL_ASSET_SEARCH_ENABLED`。 |
| OCR 与 PDF 解析 | 在根目录配置中按需启用 `OCR_ENABLED` 或 `DOCLING_ENABLED`，分别安装 Tesseract 及对应语言包或 Docling CLI。 |
| 音视频 | 视频处理需要 `ffmpeg` 与 `ffprobe`。语音转写需启用 `ASR_ENABLED` 并配置 `ASR_API_KEY`。 |
| 联网搜索 | 在 AI 服务中配置 `TAVILY_API_KEY`，不使用时设置 `WEB_SEARCH_ENABLED=false`。 |

## 开发与验证

- 旧版知识库升级中文 BM25：暂停知识库读写，在 `ai-service/` 运行 `python -m scripts.reindex_sparse` 预检，再加 `--apply` 备份集合并重建稀疏索引。新建库无需执行。
- 后端测试：在 `backend/` 运行 `mvn test`。
- 前端类型检查与构建：在 `web/` 运行 `npm run build`。
- [RAG 评测](ai-service/evaluation/rag/)：在 `ai-service/` 运行 `python -m evaluation.rag.retrieval.metrics` 查看离线算分示例。真实检索和评分见[知识库导入与评测](knowledge-base/README.md#导入与评测)，对照实验见 [experiments/](ai-service/evaluation/rag/experiments/)。
- 旧版检索评估：在 `ai-service/` 运行 `python -m evaluation.evaluate_rag`，需提前导入[评估用例](ai-service/evaluation/datasets/rag_cases.json)对应的知识文档。
- [模型微调脚本](ai-service/fine_tuning/)包含重排序与文本向量模型的训练示例，不是启动应用的前置步骤。

## 作者与维护者

[lvpin (@lvpgit)](https://github.com/lvpgit)
