# WorkPilot

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。项目目标不是做一个简单聊天 Demo，而是实现“知识检索、工具调用、工单流转、人机协同、知识沉淀”的完整闭环。

## 技术栈

- 后端业务服务：Spring Boot、MyBatis、Maven、MySQL、Redis
- AI 服务：FastAPI、LangGraph、LangChain、RAG、向量数据库
- 前端后台：Vue 3、TypeScript、Vite
- 基础设施：Docker Compose、MySQL、Redis Session、Redis Checkpoint、MinIO、Qdrant

## 模块边界

```text
web/                 Vue 企业后台
backend/             Spring Boot 业务后端
ai-service/          FastAPI Agent/RAG 服务
infra/mysql/init/    MySQL 初始化脚本
docs/                架构、路线图、接口约定
```

## 本地启动顺序

1. 复制环境变量：

```powershell
Copy-Item .env.example .env
Copy-Item ai-service/.env.example ai-service/.env
```

根目录 `.env` 用于 Docker Compose 和后端，`ai-service/.env` 用于 FastAPI Agent/RAG 服务。
两份本地 `.env` 都不提交到 Git，分别与同目录下的 `.env.example` 保持同步。

2. 启动基础设施：

```powershell
docker compose up -d mysql redis redis-checkpoint minio qdrant
```

3. 启动后端：

```powershell
cd backend
mvn spring-boot:run
```

4. 启动 AI 服务：

```powershell
cd ai-service
conda activate agent-dev
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8001
```

5. 启动前端：

```powershell
cd web
npm install
npm run dev
```

## 接口文档

后端启动后可以访问 Swagger UI：

```text
http://localhost:8080/api/swagger-ui/index.html
```

OpenAPI JSON：

```text
http://localhost:8080/api/v3/api-docs
```

## 测试

后端测试：

```powershell
cd backend
mvn test
```

前端构建校验：

```powershell
cd web
npm run build
```

## 当前能力

- 用户登录与角色模型
- Redis Session 登录态、权限校验和审计日志
- 知识文档上传、多版本治理、文档详情、版本 chunk 查看、版本差异对比、索引失败重试、版本回滚、文档停用/启用/软删除、手动物理清理、结构化 block 持久化、block-aware 切分、dense/sparse embedding 和 Qdrant native hybrid 检索
- LangGraph Agent、工具调用、RAG 路由、query rewrite、Qdrant RRF 混合召回和本地 model rerank
- 基于 `conversation_id -> thread_id` 的短期多轮记忆、上下文窗口裁剪和较早消息摘要
- 可配置 Redis checkpointer、7 天 TTL、读取续期和跨服务重启恢复
- Agent 异步 run、SSE 执行事件、最终回答流式输出、会话历史展示、本轮聊天附件和历史附件预览
- Agent 附件资源和处理文本持久化，已保存原始附件、派生附件、OCR/ASR/文档解析文本片段，并支持将整个附件或文本片段创建为知识文档，也可追加为已有文档新版本；导入关系会持久化记录
- Agent 会话标题自动填充、历史 run 详情展示和历史回答一键创建工单
- Agent 只读工单查询工具 `search_tickets`，通过 backend 内部接口查询业务工单
- Agent 写操作人工确认链路：`create_ticket` 触发 LangGraph `interrupt`，前端确认 / 拒绝 / 编辑后通过 resume 继续执行
- Agent 工单状态更新工具 `update_ticket_status`，在工具内部触发 `interrupt`，人工确认后调用 backend 内部接口修改工单状态
- 工单创建与状态流转
- 前端工作台、ChatGPT 式聊天页面、知识库文档与版本管理、工单和审计日志页面

当前进度：Agent、工单、会话、SSE 流式输出、人工确认写操作和知识库治理已形成可用闭环。RAG 已完成 hybrid search、本地 reranker、结构化 block-aware chunk 和多格式文档解析，当前知识库支持 `.txt/.md/.pdf/.docx/.xlsx/.csv`。聊天附件已支持文本/文档解析、图片多模态输入、Tesseract OCR 补充文本、音频 ASR 和视频多模态理解；图片、音频、视频处理结果会作为本轮附件上下文参与 Agent 回答，失败、空结果或低置信度时不阻塞主流程。视频附件已完成端到端联调：后端保存原视频，使用 ffprobe 获取时长，按视频全时长均匀抽取动态数量关键帧，同时使用 ffmpeg 抽音频做 ASR，关键帧作为派生图片传给 Vision LLM。PDF 解析已支持按页混合判断，低文本扫描页会渲染成图片后走 OCR，低文本页和显著图片页会作为派生图片输入 Vision。前端聊天页面已改为左侧会话栏、右侧聊天线程和底部固定输入框的主流 LLM 页面形态；历史图片附件可直接内嵌展示，PDF 点击后优先浏览器预览，DOCX 点击后展示解析文本预览，其他附件保留打开或下载兜底。附件持久化结果可在历史详情中查看，管理员可将整个附件或文本片段沉淀为新知识文档，也可追加为已有知识文档的新版本；导入关系会持久化记录，刷新后仍能展示真实已导入状态。Vision summary 持久化第一版已接入：原始图片、PDF 页面派生图和视频关键帧会调用 ai-service 生成视觉摘要，并保存为 `vision_summary` 附件片段。Image embedding 索引第一版已接入：原始图片、PDF 页面派生图和视频关键帧会调用 ai-service 图文 embedding 接口，并写入独立 Qdrant collection `workpilot_multimodal_assets`；当前已提供文搜图调试接口，并已把历史视觉资源召回接入 Agent 主链路，命中资源的视觉摘要会进入回答上下文，配置启用时还会把少量命中图片重新作为 image_url 发给 Vision LLM。

## 关键文档

- [项目总览](PROJECT_OVERVIEW.md)
- [交接记录](HANDOFF.md)
- [RAG 检索链路](docs/rag.md)
- [LangGraph 工作流](docs/langgraph.md)
- [LangGraph 记忆机制](docs/langgraph-memory.md)
- [实时通信协议](docs/realtime-protocols.md)
- [LangChain / LangGraph Streaming](docs/langchain-langgraph-streaming.md)
- [模型微调学习笔记](docs/fine-tuning-learning.md)
- [Reranker 微调实验计划](docs/reranker-finetuning-plan.md)
- [多模态学习笔记](docs/multimodal-learning.md)
- [多模态 Embedding 学习笔记](docs/multimodal-embedding-learning.md)
- [附件内容持久化方案](docs/attachment-persistence-plan.md)
- [开发路线图](docs/roadmap.md)

## 后续演进

详见 [docs/roadmap.md](docs/roadmap.md)。
