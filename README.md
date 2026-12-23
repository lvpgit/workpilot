# WorkPilot

面向企业内部知识查询与工单协作的 AI 助手。用户可以在同一段对话里查阅制度、追问附件细节，再把需要处理的问题转成工单。涉及创建工单或修改状态时，Agent 会暂停，等待用户确认、编辑或拒绝。

例如，上传权限申请指南后，可以先问“申请生产环境权限需要谁审批？”，再说“帮我创建一张权限申请工单”。用户可以在提交前修改工单内容，确认后继续执行。

## 核心功能

- **会话与任务**：异步执行 Agent 任务，限制同一会话并发运行，通过 SSE 推送执行步骤和增量回答。支持历史会话、上下文裁剪和历史消息摘要。
- **工具与人工审核**：支持工单查询、创建、状态更新和可选的联网搜索。写操作通过 LangGraph 的 `interrupt` / `resume` 暂停与恢复。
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

MySQL 首次创建数据卷时运行[初始化脚本](infra/mysql/init/001_schema.sql)。已有数据卷不会自动重跑脚本。启动应用前请确认 MySQL 和 Redis 已就绪。

> 若新库初始化在 `ADD COLUMN IF NOT EXISTS` 处报语法错误，请先用 `docker compose logs mysql` 确认。仅对全新空库，可在脚本副本中跳过用于旧库补列的 `ALTER TABLE` 语句，保留建表和初始数据语句，待 MySQL 启动后手动导入。不要用初始化脚本覆盖已有数据。

### 3. 分别启动三个服务

**终端一：AI 服务**

```powershell
cd ai-service
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
python -m uvicorn app.main:app --port 8001
```

**终端二：业务后端**

```powershell
cd backend
mvn spring-boot:run
```

**终端三：Web 前端**

```powershell
cd web
npm ci
npm run dev
```

全新数据库会为三个演示账号分别生成随机密码。首次登录时，在本机 MySQL 客户端连接业务库，执行 `SELECT password FROM users WHERE username = 'admin';` 查看管理员的初始密码。请勿分享查询结果。已有数据库不会自动更换密码，请自行重置旧演示账号的密码。

打开 [WorkPilot](http://localhost:5173)，使用本地账号登录。可先上传一份 Markdown 文档，待索引完成后在新对话中提问。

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
