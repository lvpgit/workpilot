# WorkPilot 交接记录

更新时间：2026-07-14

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

## 当前进度摘要（2026-07-14）

- Agent 主链路已形成闭环：多轮对话、RAG、工具调用、联网搜索、SSE 流式输出、历史会话和人工确认写操作均已跑通。
- 知识库治理已完成第一版：主文档 + 多版本 + active version + 状态隔离 + 版本详情/差异/回滚/删除/清理。
- RAG 增强已完成第一轮：标题/段落感知切片、dense/sparse 索引、Qdrant native hybrid search、本地 reranker 和离线评估。
- 文档格式增强已完成第一版：支持 `.txt/.md/.pdf/.docx/.xlsx/.csv`，解析结果保存为 `ParsedDocumentBlock`，chunker 优先按 block 切分。
- 聊天附件多模态图片链路已完成并联调通过：文本/文档附件会解析为本轮上下文，图片附件会保存到 MinIO，ai-service 通过 backend 内部接口下载 bytes 并转为 `data:image/...;base64`，再以 `image_url` 传给支持视觉输入的 LLM。
- chunk 已保存 `source_block_type` 和 `source_metadata_json`，可记录 PDF 页码、表格 sheet/行号等定位信息。
- 图片附件 OCR 第一版已接入：backend 调用本机 Tesseract 识别图片文字，结果写入本轮 `AgentChatAttachment.contentText` 并随 attachments 传给 ai-service；ai-service 会把 OCR 文本拼入当前用户消息，同时仍把原图作为 Vision 输入。OCR 失败、空结果或低置信度时不阻塞 Agent。
- 音频附件 ASR 第一版已完成并联调通过：前端可上传 `.mp3/.wav/.m4a`，backend 保存音频到 MinIO，调用 OpenAI-compatible ASR 转写，transcript 写入本轮 `contentText` 并参与 Agent 回答。
- 视频附件增强版已完成并联调通过：前端可上传 `.mp4/.webm/.mov/.avi`，backend 保存原视频到 MinIO，使用 ffprobe 获取视频时长，按全时长均匀抽取动态数量关键帧，并使用 ffmpeg 抽取音频交给 ASR；关键帧会作为派生图片附件上传到 MinIO，ai-service 下载后转成 `data:image/...;base64`，以多图 Vision 输入参与本轮回答。抽帧失败不阻断音频 ASR，单帧失败会继续抽后续帧。
- 扫描/混合型 PDF 已接入：PDF parser 按页先提取文本，文本足够的页保留原始文本，文本不足的页会渲染成图片并复用 OCR，OCR 文本作为该页 `PAGE` block；聊天附件还会将低文本页和包含显著图片的页渲染成派生图片，通过 `pdf_page_vision` 传给 Vision LLM。对于图文混合 PDF，文本会进入本轮用户消息文本，页面图片会作为多模态 `image_url` 同轮输入。
- 前端聊天页面已完成阶段性改版：左侧独立会话列表、右侧当前聊天线程、底部固定输入框、空白新对话入口和独立滚动区域已经接入，整体交互更接近主流网页 LLM 聊天界面。
- 历史附件展示已接入：历史 run 会返回附件元数据，前端可在聊天历史中直接展示图片附件；不适合内嵌展示的附件点击卡片打开。PDF 会优先走浏览器新标签页预览，DOCX 会调用后端解析接口并在前端弹层展示文本预览，其他不适合浏览器预览的文件保留下载兜底。
- 附件内容持久化阶段 A/B/C 已完成：run 创建后保存原始附件、派生附件和当前已生成的处理文本；前端历史附件详情弹层可展示持久化资源、文本片段和真实导入状态；管理员可在确认表单中将整个附件、单个文本片段或多个附件文本片段导入为新的知识文档，或追加为已有知识文档的新版本。导入成功后会写入 `agent_attachment_knowledge_imports`，刷新页面后仍能看到片段导入到的文档和版本；后端会拒绝已导入片段的重复导入请求。

当前多模态附件、聊天前端体验和附件内容持久化阶段已收口：文本/文档、图片 Vision、图片 OCR、音频 ASR、视频 transcript + 全时长均匀关键帧、PDF 低文本页 OCR 和 PDF 页面派生图片 Vision 都已能参与本轮问答；历史附件也能在聊天记录中查看或打开。当前已持久化原始附件、派生附件以及现有文本处理结果，并支持由管理员手动导入知识库；Vision summary 持久化第一版已接入，会把原始图片、PDF 页面派生图和视频关键帧摘要保存为 `vision_summary` segment。Image embedding 索引第一版已接入，会把图片类附件写入独立 Qdrant collection，并提供文搜图调试接口；Agent 主链路已接入历史视觉资源召回，命中资源的 `vision_summary` 会进入回答上下文，配置启用时还会把少量命中图片重新作为 image_url 发给 Vision LLM。

## 历史阶段摘要

- 2026-06 上旬：完成 LangGraph Agent 主链路、Redis checkpointer、长对话窗口裁剪和早期消息摘要。
- 2026-06 中旬：完成 Agent 异步 run、SSE 事件流、最终回答流式输出、历史会话展示和历史回答转工单。
- 2026-06 中旬：完成 `search_tickets`、`web_search`、`create_ticket`、`update_ticket_status` 等工具，并接入信息来源路由和人工确认。
- 2026-06 中下旬：完成 RAG 第一轮增强，包括 native hybrid search、本地 reranker、离线评估和最近知识片段复用。
- 2026-06 下旬：完成知识库文档版本治理、详情页、版本差异、回滚、删除、停用/启用、手动物理清理。
- 2026-06 底至 2026-07-01：完成文档多格式解析、block-aware chunk、聊天附件文本化解析，以及图片附件多模态问答链路。
- 2026-07-02：完成图片附件 OCR 第一版、Tesseract 命令路径接入、stderr/stdout 分离、TSV 置信度过滤和 OCR 失败非阻塞降级。
- 2026-07-05：完成音频附件 ASR 第一版代码接入和真实联调，音频 transcript 可进入 Agent 本轮回答。
- 2026-07-05：完成视频附件第一版闭环，视频可抽音频转写、保留调试音频、抽关键帧并作为 Vision 图片输入参与 Agent 回答。
- 2026-07-08：完成视频抽帧增强，改为 ffprobe 获取时长后全时长均匀抽帧，实际帧数由目标间隔和最大帧数动态决定，并补充抽帧/ASR/派生附件日志。
- 2026-07-07：完成 PDF 按页混合判断第一版，文本页直接提取，低文本扫描页渲染成图片后走 OCR；聊天附件会把低文本页和显著图片页渲染成派生图片并传给 Vision LLM。
- 2026-07-09：完成聊天页面前端体验收口：左侧会话栏、右侧聊天线程、固定底部输入框、历史图片附件内嵌展示、附件点击打开、PDF 浏览器预览和 DOCX 文本预览。
- 2026-07-12：完成附件内容持久化和手动入库第一版：原始/派生附件资源、OCR/ASR/文档解析文本片段、附件到知识文档版本的导入关系均已落库；前端附件详情可查看处理结果和导入状态，后端会拦截重复导入。
- 2026-07-12：接入 Vision summary 持久化第一版：backend 调用 ai-service `/attachments/vision-summary`，将原始图片、PDF 页面派生图和视频关键帧生成摘要，并作为 `vision_summary` 附件片段保存。
- 2026-07-12：接入 image embedding 索引第一版：ai-service 新增 `/embeddings/multimodal/image` 和 `/embeddings/multimodal/text`，backend 保存图片类附件后自动生成 image embedding 并写入 `workpilot_multimodal_assets`。
- 2026-07-14：完成多模态检索主链路联调：文搜图可召回历史图片、PDF 页面图和视频关键帧；Agent 路由支持 `multimodal/both`，命中资源的 `vision_summary` 会进入回答上下文，配置启用时还会把少量命中图片重新作为 `image_url` 发给 Vision LLM。

## 当前已完成能力

- 前端：工作台、知识库、工单、审计日志、会话历史、SSE 流式回答、人工确认卡片、聊天附件上传、主流聊天页布局和历史附件预览。
- 后端：登录/权限、Redis Session、Agent run、会话锁、工单、知识库治理、内部工具接口、审计日志。
- ai-service：LangGraph 工作流、RAG 路由、工具调用、联网搜索、interrupt/resume、Redis checkpointer、上下文裁剪、摘要、本轮附件上下文拼接、OCR/ASR 文本拼接、图片附件、视频关键帧和 PDF 页面派生图片的多模态 `image_url` 输入。
- RAG：文档解析、结构化 block、chunk 元数据、dense/sparse hybrid search、本地 reranker、版本/状态过滤和评估脚本。
- 存储：MySQL、Redis、Redis checkpoint、MinIO、Qdrant 均已接入本地开发链路。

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

### 附件内容持久化方案

```text
docs/attachment-persistence-plan.md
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
mvn.cmd -q test
```

前端：

```powershell
cd web
npm.cmd run build
```

当前最近验证：后端主代码 `mvn.cmd -q -DskipTests compile` 通过，ai-service `python -m compileall app` 通过。完整测试编译当前会被既有 `AgentRunControllerTest` / `AgentRunServiceTest` 构造器过期问题阻断，需后续单独修复测试桩。

## 下一步建议继续做

当前状态：知识库文档格式增强、聊天附件文本解析、图片多模态问答、图片 OCR 补充文本、音频 ASR、视频全时长均匀抽帧理解、PDF 图文混合附件处理、聊天前端体验改版、附件持久化、手动导入知识库和多模态向量召回都已跑通。知识库上传文件会进入 `block -> chunk -> embedding -> Qdrant -> 检索` 链路；聊天附件默认仍只服务本轮问答，但已保存原始/派生资源和处理文本，管理员可手动将有价值的附件内容转成知识文档版本。图片、PDF 页面图和视频关键帧还会写入多模态向量库，后续对话可通过文搜图召回，并可把命中图片重新发给 Vision LLM。

建议后续顺序：

1. 多模态知识库第一版已收口，下一步优先做产品体验或管理能力收尾，例如弱化前端 citations 展示、补附件资源管理入口、按会话查看历史附件资源。
2. 如果继续增强多模态质量，再考虑多图重传数量调优、多模态 rerank、文本知识片段与视觉资源的融合排序。
3. 视频、OCR、ASR 的效果优化暂缓，后续按真实样例再评估抽帧参数、PaddleOCR、云 OCR、Whisper 类模型或更强视觉/语音模型。

暂缓：单独 category filter、权限感知检索、query decomposition、context compression、线上反馈闭环和生产级 SSE/并发治理。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md、PROJECT_OVERVIEW.md、docs/roadmap.md、docs/api-contract.md 和 docs/attachment-persistence-plan.md，然后继续做产品体验或管理能力收尾；如果继续多模态方向，则优先评估多图重传、rerank 或跨文本/视觉资源融合排序。
```

如果继续人工确认主线，可以说：

```text
请先阅读 HANDOFF.md、PROJECT_OVERVIEW.md、docs/api-contract.md 和 docs/langgraph-interrupt-human-in-the-loop.md，然后继续扩展需要人工确认的 Agent 写操作工具。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。
