# 开发路线图

## 已完成：Phase 1 能跑通的闭环

- 后端健康检查、工单基础接口、知识库基础接口、Agent 转发接口
- AI 服务提供 `/agent/chat` 接口，先返回可解释的模拟工作流结果
- 前端完成后台骨架、工作台、知识库、工单页面
- Docker Compose 启动 MySQL、Redis、MinIO、Qdrant

## 已完成：Phase 2 企业后端基本功

- RBAC 权限模型
- MyBatis 接入真实表
- 工单状态机
- 操作审计日志
- Redis 会话缓存
- OpenAPI 接口文档

## 已完成：Phase 3 RAG 与质量控制

- 文档上传到 MinIO
- 文档解析、标题/段落感知切分、向量化
- Qdrant dense 检索与 native hybrid 检索
- 答案引用来源展示
- 检索质量评价
- 检索路由、query rewrite、向量阈值过滤、Qdrant RRF 混合召回和本地 model rerank

## 已完成：Phase 4 LangGraph 短期记忆持久化

- `conversation_id -> thread_id`
- `messages` 与精简 `conversation_history`
- 单轮临时状态重置
- 前端生成会话 ID，并支持新建会话
- 独立 `redis:8.2.6` checkpoint 服务
- memory/Redis checkpointer factory
- 7 天 TTL、读取续期、跨 ai-service 重启恢复和会话隔离
- `/health` 暴露 checkpointer provider 与 ready 状态

## 已完成：Phase 5 长对话上下文治理

- 已完成阶段一：`call_llm_node` 调用 LLM 前构建受控上下文窗口，避免完整 `messages` 无限发送给模型
- 已完成阶段一：保留首条 system prompt、当前用户问题、最近消息和尾部工具调用链
- 已完成阶段一：上下文窗口默认值调整为 `48` 条消息上限、最近 `32` 条消息和 `24000` 字符上限，并同步到 `ai-service/.env.example`
- 已完成阶段一：同一会话内 RAG 追问会优先判断并复用最近知识片段，足够回答时跳过重复 Qdrant 检索
- 已完成阶段一：Agent 响应 `steps` 暴露 `retrieval_route`、`retrieval_reason`、`retrieval_query` 和 `retrieval_error`
- 已完成阶段一：`/health` 暴露上下文窗口配置和 `RAG_CONTEXT_REUSE_ENABLED`
- 已完成阶段二：`summarize_messages_node` 会在消息过多时生成 `conversation_summary`，并用 `RemoveMessage` 删除较早消息
- 已完成阶段二：`call_llm_node` 会在 LLM 输入中临时注入较早对话摘要，不把摘要写回 `messages`
- 已完成阶段二：`/health` 暴露摘要开关、触发阈值、保留消息数和摘要最大长度
- 已完成阶段二：`docs/langgraph-memory.md` 已记录 checkpointer 创建/复用时机，以及摘要只影响最新 State 和后续 checkpoint 的原理
- 已完成普通对话和 RAG 追问前端联调，最近知识片段复用能够减少重复检索
- 已完成 Redis checkpointer 下的跨重启恢复、会话隔离、TTL 和读取续期验证

## 已完成：Phase 6 会话安全与 checkpoint 清理

- 已完成会话归属模型：新增 `agent_conversations` 表，`agent_runs` 补充 `owner_username`
- 已新增 `AgentConversation` 实体、`AgentConversationMapper` 和启动时 schema initializer
- 已完成 `AgentConversationService`，支持创建、列表、归属校验、touch 和软删除
- 已新增 `POST /api/agent/conversations` 和 `GET /api/agent/conversations`
- 已将 `POST /api/agent/chat` 接入用户归属校验，并写入 `agent_runs.owner_username`
- 前端已切换为通过后端创建、查询和选择 Agent 会话，不再自行生成可用的 `conversationId`
- ai-service 已新增 `DELETE /agent/checkpoints/{conversation_id}`，用于删除 LangGraph checkpoint thread
- backend 已新增 `DELETE /api/agent/conversations/{conversationId}`，并调用 ai-service checkpoint 清理接口
- 前端已新增删除/清除会话入口，删除后会自动切换或新建会话
- 已完成真实联调：创建/选择会话、运行 Agent、归属校验、删除业务会话和 checkpoint 清理流程均已通过

## 已完成：Phase 6.5 并发治理

- 在多标签页、自动重试或多实例部署前，为同一 `thread_id` 增加串行化或并发控制
- 已完成底座：`agent_conversations` 新增运行锁字段，启动时可为旧表补字段，Mapper 已提供抢锁和释放锁的原子 SQL
- 已完成服务端接入：`AgentConversationService` 和 `AgentService.chat(...)` 使用运行锁包裹 ai-service 调用，成功和异常都会释放锁
- 删除运行中的会话会返回 `409 CONFLICT`
- 已完成前端接入：`409 CONFLICT` 会展示会话处理中提示，Agent 运行中禁用会话切换、新建和删除
- 已完成真实多标签页联调：同一会话同时发起两个 Agent 请求时，第二个请求会被服务端运行锁拦截，并在前端展示处理中提示

## 已完成：Phase 7 Agent 实时执行过程、流式输出与历史会话

- 已新增 `docs/realtime-protocols.md`，记录 Polling、SSE、WebSocket、fetch stream 的区别和 WorkPilot 推荐路线
- 推荐采用 `POST /api/agent/runs` 创建运行任务，`GET /api/agent/runs/{runId}/events` 使用 SSE 推送事件，
  `GET /api/agent/runs/{runId}` 作为断线兜底
- 已在 `docs/api-contract.md` 补充异步 run 与 SSE 事件流接口契约
- 已完成 `agent_runs` 异步任务字段、旧表补字段逻辑、Mapper 底座和提交/状态响应模型
- 已接入 `AgentRunService` 和 `AgentRunController`，跑通 `POST /api/agent/runs` 与 `GET /api/agent/runs/{runId}`
- 已接入后台任务执行器，将 run 状态推进为 `RUNNING -> COMPLETED / FAILED`，并保存最终结果或失败信息
- 已接入 `GET /api/agent/runs/{runId}/events?token=...`，通过短期 `sseToken` 订阅 SSE run 事件
- 已新增 `AgentRunEventHub`，后台任务执行器可以把 `run_status`、`run_started`、`step`、`answer_delta`、`completed`、`failed` 等事件直接推给当前 SSE 连接，并缓存少量近期事件供订阅端恢复
- 已能实时展示 Agent 执行状态和步骤增量，并已接入 LLM chunk streaming，通过 `answer_delta` 实现最终回答流式输出
- ai-service 已新增 `/agent/chat/stream`，基于 LangGraph `stream_mode=["updates", "custom"]` 输出 SSE 事件；最终回答节点内部调用 LangChain ChatModel `stream(...)`，再通过 `get_stream_writer()` 主动写出 `answer_delta`
- 前端已接入异步 run + SSE：提交 Agent 时调用 `POST /api/agent/runs`，随后用 `EventSource` 订阅 events；监听 `answer_delta` 实时追加回答，SSE 断线时会通过 `GET /api/agent/runs/{runId}` 轮询恢复终态
- 前端已增加回答缓冲渲染层，先缓存后端不均匀到达的 chunk，再按短间隔平滑显示，避免一段一段跳出
- 已完成真实前端验证：运行状态可以变化、步骤可以增量展示、最终回答可以流式输出并在结束后回到完整结果
- 当前 SSE 鉴权采用短期 `sseToken`；后续可补充 token 刷新、断线补发和生产级网关配置
- 已新增 `GET /api/agent/conversations/{conversationId}/runs?limit=50`，用于查询指定会话历史 run
- 前端已接入历史会话展示，会展示历史问题、回答、状态、步骤、引用、异常信息和附件元数据
- 已完成会话标题自动填充：运行结束后会用用户首个问题补齐空标题，前端刷新会话列表后展示可读标题
- 已完成历史回答转工单：历史 run 建议人工介入时，前端可基于历史问题和回答创建真实工单
- `AgentRunEventHub` 已增加单 run 最大缓存事件数配置，当前边界暂不继续扩展

## 已完成：Phase 8 Agent 工具调用增强

- 已完成只读工单查询工具 `search_tickets`，支持按关键词、状态、优先级和数量上限查询工单
- 已新增 backend 内部 Agent 工具接口，ai-service 通过 `X-Internal-Agent-Token` 调用 backend，不直接连接 MySQL
- Agent 可以在用户询问“最近有哪些高优先级工单”“某类问题有没有已创建工单”时调用工具查询业务数据
- 前端真实联调已通过，可以看到 `search_tickets` 工具查询结果
- 已完成联网搜索工具 `web_search`，用于查询外部互联网、最新消息、新闻资讯和公开产品动态
- 已完成信息来源路由重构：`decide_retrieval_node` 会判断 `source_route=rag|reuse_recent|tool|direct`
- 工单业务数据查询和联网搜索类问题会跳过 RAG，`steps` 会展示 `source_route=tool`、`tool_hint=...`、`retrieval_route=skip` 和跳过原因
- Phase 8 工具主要聚焦查询和回答；写操作已进入 Phase 9 人工确认链路。

## 已完成：Phase 9 LangGraph interrupt/resume 人工确认

- 已新增 `docs/langgraph-interrupt-human-in-the-loop.md`，记录 LangGraph `interrupt`、`Command(resume=...)`、checkpointer 和 Human-in-the-Loop 的关系
- 已完成第一个敏感写工具 `create_ticket`：Agent 可以提议创建工单，但真实写操作需要人工确认
- ai-service 已新增 `human_approval_node`，在敏感工具执行前调用 `interrupt(...)` 并返回待确认 payload
- ai-service 已新增通用 `execute_approved_action_node`，根据 `approve / reject / edit` 决策执行或取消敏感工具
- ai-service 已新增 `/agent/chat/resume/stream`，使用 `Command(resume=...)` 从同一 `conversation_id/thread_id` 的 checkpoint 继续执行
- backend 已透传 `human_interrupt` SSE 事件，并新增 `WAITING_FOR_HUMAN` run 状态
- backend 已新增 `POST /api/agent/runs/{runId}/resume`，用于提交人工确认结果并继续代理 ai-service resume stream
- 前端已展示人工确认卡片，支持确认、拒绝和编辑 JSON 后确认
- `human_interrupt` 后会释放短时运行锁；同一会话存在 `WAITING_FOR_HUMAN` run 时会拒绝新 Agent run，避免覆盖未恢复的 checkpoint
- 已完成真实联调：确认、拒绝、编辑三类操作均能恢复 Agent 执行并返回最终结果
- 已新增第二个写工具 `update_ticket_status`：Agent 可以提议修改工单状态，工具内部触发 `interrupt(...)`，前端确认 / 拒绝 / 编辑后通过 resume 继续执行
- 工具内部 `interrupt` 场景已补充 `GraphInterrupt` 放行逻辑，避免暂停信号被工具执行节点当作普通异常吞掉
- 工单查询、创建、状态更新工具的 backend 调用失败已改为结构化工具结果，避免普通业务失败直接阻断 Agent 后续回答

## 已完成：Phase 10 RAG 增强

- 已新增更丰富的 `rag_cases.json` 评估集，并支持保存 raw / filtered / final hits。
- 已完成标题/段落感知 chunker，chunk metadata 支持更细的标题、层级和预览信息。
- 已升级 Qdrant 到 `v1.17.1`，并接入 Qdrant native hybrid search。
- 索引阶段由 backend 调用 ai-service `/embeddings/knowledge`，同时获取 dense embedding 和 FastEmbed sparse embedding。
- Qdrant collection 使用 `workpilot_knowledge_chunks_hybrid`，写入 named dense vector 和 named sparse vector。
- 查询阶段由 ai-service 生成 dense/sparse query，使用 Qdrant prefetch + RRF fusion 做混合召回。
- 已新增 rerank provider：保留原 LLM rerank，新接入 `BAAI/bge-reranker-v2-m3` 本地模型重排。
- model rerank 已改为按分数排序取 TopN，不再使用固定阈值过滤，避免不同问题分数分布差异导致候选被清空。
- 用户已完成前后端联调：知识文档可重建为 dense/sparse 索引，Agent 问答可检索出相关片段并展示引用。
- 最新一次 model rerank 评估结果为：`routeAccuracy=100%`、`finalExpectedDocumentHitRate=100%`、`finalExpectedHeadingHitRate=100%`、`finalExpectedKeywordsHitRate=76%`、`queryRewriteAccuracy=75%`、`rerankedButNoResultCases=0`。

## 已完成：Phase 11 知识库文档版本治理

- 已新增 `knowledge_document_versions` 表，用于保存同一知识文档的多个历史版本。
- `knowledge_documents` 已新增 `active_version_id`、`updated_at`、`deleted_at`，主表保存当前激活版本和当前版本文件快照。
- `knowledge_chunks` 已新增 `document_version_id`，chunk 明确绑定到具体文档版本。
- 首次上传文档会自动创建 v1；上传新版本会创建递增版本号，并在索引成功后激活新版本。
- 旧版本会标记为 `ARCHIVED`，旧 chunk、旧 Qdrant point 和 MinIO 原文件默认保留。
- Qdrant payload 已新增 `documentVersionId`、`versionNo`、`isActiveVersion`、`documentStatus` 和 `versionStatus`。
- ai-service dense / hybrid 检索均已加 active version filter，只召回当前激活、文档状态为 `ACTIVE` 且索引完成的版本。
- 前端知识库页面已展示当前激活版本 ID，并支持在指定文档行上传新版本。
- 用户已完成上传联调：上传新版本后旧版本会被标记为过时/归档，新版本成为当前 RAG 检索版本。

## 已完成：Phase 12 知识库文档管理深化

- 前端已支持版本列表，展示版本号、状态、文件名、大小、创建时间、索引时间和错误信息。
- 已支持历史版本回滚：管理员可选择历史 `INDEXED` / `ARCHIVED` 版本重新激活，并同步 MySQL 当前版本快照和 Qdrant active payload。
- 已支持版本软删除：当前激活版本不可直接删除，非激活版本可标记为 `DELETED`。
- 已支持主文档停用：主文档状态更新为 `INACTIVE`，Qdrant 中该文档全部向量 `isActiveVersion=false`，默认 RAG 不再召回。
- 已支持主文档启用：恢复主文档 `ACTIVE`，并重新激活当前 `active_version_id` 对应版本。
- 已支持主文档软删除：主文档写入 `deleted_at`，全部历史版本标记为 `DELETED`，Qdrant payload 同步为 `documentStatus=DELETED` 和 `versionStatus=DELETED`。
- 已完成文档详情页：前端可在知识库列表打开详情面板，查看基础信息和版本历史。
- 已完成版本 chunk 查看：可查看指定版本实际入库的切片内容、向量 ID 和索引状态。
- 已完成版本差异对比：可选择两个版本，对比新增、删除、变更和未变更切片，并查看差异预览。
- 已完成索引失败重试：管理员可对 `INDEX_FAILED` 版本执行重试索引，成功后刷新版本状态并激活该版本。
- 已完成手动物理清理：管理员可清理已软删除主文档或 `DELETED` 版本，删除 MySQL 记录、chunk、Qdrant point 和 MinIO 原文件。

## 已完成：Phase 13 文档格式增强与多模态入口

- 已完成第一版多格式解析：`.txt/.md/.pdf/.docx/.xlsx/.csv` -> `ParsedDocumentBlock` -> block-aware chunk -> embedding -> Qdrant。
- 已保存来源定位 metadata：PDF 页码、表格 sheet/行号、block 类型等信息已进入 chunk/Qdrant payload。
- 已完成聊天附件第一版：前端可上传 `.txt/.md/.pdf/.docx/.xlsx/.csv`，后端解析文本，ai-service 将附件内容临时加入本轮 LLM 上下文。
- 已完成图片附件第一版：前端可上传 `.png/.jpg/.jpeg/.webp`，后端保存到 MinIO，ai-service 通过内部接口下载 bytes 并转成 `data:image/...;base64`，再作为多模态 `image_url` 输入传给 LLM。
- 已完成图片 OCR 第一版：backend 调用本机 Tesseract，使用 TSV 置信度过滤保留较可信文本，并把 OCR 文本作为本轮附件上下文传给 ai-service；OCR 失败、空结果或低置信度不阻塞原图 Vision 输入。
- 已完成音频附件 ASR 第一版并联调通过：前端允许上传 `.mp3/.wav/.m4a`，backend 保存音频到 MinIO，调用 OpenAI-compatible `/audio/transcriptions` 转写，并把 transcript 作为本轮 `contentText` 传给 ai-service；ASR 未启用、空结果或失败时不阻塞 Agent。
- 已完成视频附件增强版并联调通过：前端允许上传 `.mp4/.webm/.mov/.avi`，backend 保存原视频到 MinIO，使用 ffprobe 获取时长，按视频全时长均匀抽取动态数量关键帧，并使用 ffmpeg 抽取音频交给 ASR；关键帧作为派生图片附件进入 ai-service，多图 Vision 输入和音频 transcript 会共同参与本轮回答。
- 已完成扫描/混合型 PDF：PDF parser 按页先提取文本，文本足够页保留原始文本，文本不足页会渲染成图片并复用 OCR，OCR 文本作为该页 `PAGE` block；聊天附件还会将低文本页和包含显著图片的页渲染成派生图片，通过 `pdf_page_vision` 传给 Vision LLM。
- 当前边界：聊天附件默认不自动进入知识库、不自动写 Qdrant、不作为长期记忆；OCR/ASR/文档解析文本会持久化为附件 segment，管理员确认后可手动导入知识库。
- 当前边界：多模态附件当前阶段已完成并通过联调；附件内容持久化 / 多模态知识库已形成方案文档 `docs/attachment-persistence-plan.md`，阶段 A/B/C 第一版已完成，整个附件或附件文本片段可创建新知识文档，也可追加为已有知识文档新版本，并会记录片段到知识文档版本的导入关系。Vision summary 持久化第一版、image embedding 索引、文搜图调试接口和 Agent 主链路历史视觉资源召回均已接入；配置启用时还会把少量命中图片重新作为 `image_url` 发给 Vision LLM。


## 已完成：Phase 14 聊天页面体验与历史附件展示

- 前端聊天页面已改为更接近主流网页 LLM 的布局：左侧会话栏、右侧当前聊天线程、底部固定输入框，左右区域分别独立滚动。
- 新建对话不再立即创建后端会话，而是先进入空白聊天窗口；用户首次发送消息时才创建真实会话。
- 历史 run 已支持附件展示：图片附件可直接在聊天历史中内嵌预览，不适合内嵌展示的附件点击卡片打开。
- 附件打开策略已收口：PDF 优先通过浏览器新标签页预览，DOCX 通过后端解析接口返回纯文本并在前端弹层预览，其他不适合浏览器预览的文件保留下载兜底。
- 当前边界：DOCX 预览是文本预览，不还原 Word 原始排版；XLSX、音频、视频可以后续按需要补专门预览器。

## 已完成：Phase 15 附件内容持久化与手动知识沉淀

- 已完成方案设计：见 `docs/attachment-persistence-plan.md`。
- 阶段 A 后端底座已完成：新增 `agent_run_attachments` 和 `agent_attachment_segments`，保存原始附件、派生附件和处理文本。
- 阶段 B 历史附件详情弹层已完成：前端可展示原始附件、派生资源、图片预览和持久化处理文本。
- 阶段 C 手动转入知识库已完成：管理员可将整个附件、单个文本片段或多个附件文本片段导入为新的知识文档，或追加为已有知识文档的新版本，并复用现有 chunk、embedding、Qdrant 索引链路；导入关系会落入 `agent_attachment_knowledge_imports`，附件详情可持久化展示已导入状态，后端也会拒绝重复导入已入库片段。

## 已完成：Phase 16 多模态知识库增强第一版

- Vision summary 持久化已完成并通过联调：图片、PDF 页面派生图和视频关键帧会生成文本摘要，保存为 `vision_summary` segment。
- Image embedding 索引已完成并通过联调：ai-service 生成图文对齐向量，backend 将图片、PDF 页面图和视频关键帧写入独立 Qdrant collection `workpilot_multimodal_assets`。
- 文搜图调试接口已完成并通过联调：文本 query 可生成 multimodal text embedding，并按当前用户和可选会话过滤历史视觉资源。
- Agent 主链路已接入历史视觉资源召回：路由支持 `multimodal/both`，命中资源的视觉摘要会进入回答上下文。
- 命中图片重传 Vision LLM 已完成并通过联调：配置启用时，ai-service 会把少量命中历史图片下载为 data URL，并作为 `image_url` 重新传给 Vision LLM。

## 后续：多模态质量增强

- 多模态 rerank 暂不急做；如果发现 topK 召回排序不稳定，再考虑基于 `vision_summary` 的文本 rerank、LLM rerank 或多模态 reranker。
- 跨文本知识和视觉资源融合排序暂缓；等 `both` 场景出现上下文过多或来源冲突时，再做统一候选选择。
- 视频、OCR、ASR 效果优化暂缓，后续按真实样例再评估抽帧参数、PaddleOCR、云 OCR、Whisper 类模型或更强视觉/语音模型。

## 后续：RAG 深化方向

- Query decomposition、候选去重、context compression 和线上反馈闭环继续暂缓，放在多模态附件第一版稳定之后。
- Metadata filter、权限感知检索暂缓，等业务权限模型更稳定后再推进。

## 后续：人工确认体验与写工具扩展

- 补充历史记录中的人工确认标记和审批摘要展示。
- 为更多写操作工具选择合适的人工确认形态：节点级审批适合统一治理，工具内部 `interrupt` 适合工具自包含确认。
- 继续补权限、审计、幂等和失败补偿细节。
- 评估是否将更细粒度的真实 Agent 节点执行轨迹落库。

## 后续：系统治理与生产化边界

- SSE token 刷新、`Last-Event-ID` 断线补发和生产网关配置
- 全局 Agent 并发上限、单用户并发上限、队列和拒绝策略
- 长耗时文档解析、embedding、批量索引等任务的独立异步化
- 更完整的执行轨迹落库、审计回放和容量监控

## 后续：Phase 9 项目作品化

- 完整部署文档
- 架构图、流程图、数据库设计
- 演示数据
- 简历项目描述
- 核心难点复盘
