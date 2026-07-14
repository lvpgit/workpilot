# 附件内容持久化与多模态知识库方案

更新时间：2026-07-12

## 0. 当前实现进度

2026-07-12 已完成阶段 A/B/C 第一版，并补齐“追加为已有知识文档新版本”“附件整体导入”和“导入关系记录”：

1. 新增 `agent_run_attachments` 和 `agent_attachment_segments` 表结构。
2. 新增附件资源实体、文本片段实体、Mapper 和持久化服务。
3. `AgentRunService.submitRun(...)` 会在 run 创建后写入附件资源和当前已生成的处理文本。
4. 新增 `GET /api/agent/runs/{runId}/attachments`，用于查询当前用户拥有的 run 附件详情。
5. 前端历史附件详情弹层可展示原始附件、派生资源、图片预览和持久化文本片段。
6. 新增附件导入知识库接口，管理员可导入整个附件、单个片段或多个片段，并可选择创建新的知识文档或追加为已有知识文档的新版本。
7. 新增 `agent_attachment_knowledge_imports` 关系表，导入成功后按 segment 记录导入到的知识文档和版本；附件详情接口会返回真实导入状态。
8. 后端导入接口会在导入前检查关系表；只要本次范围内存在已导入 segment，就返回 `400 BAD_REQUEST`，避免绕过前端重复导入。
9. 当前落库不改变 Agent 主链路；附件详情持久化失败只记录警告，不阻断本次 Agent 运行。
10. Vision summary 持久化第一版已接入：图片、PDF 页面派生图和视频关键帧会调用 ai-service 生成视觉摘要，并保存为 `vision_summary` segment。

当前阶段已完成多模态知识库第一版：图片、PDF 页面派生图和视频关键帧会写入独立 Qdrant collection；文搜图查询已接入，Agent 主链路可召回历史视觉资源，并在配置启用时把少量命中图片重新作为 `image_url` 发给 Vision LLM。仍未实现：图搜图查询、复杂多路融合排序和专门的多模态 rerank。

## 1. 背景

当前 WorkPilot 已经支持聊天附件参与本轮 Agent 问答，并已把附件资源和现有文本处理结果持久化：

```text
用户上传附件
-> backend 保存原始文件到 MinIO
-> backend 解析文本 / OCR / ASR / 视频抽帧 / PDF 页面派生图
-> attachments 透传给 ai-service
-> ai-service 将文本拼入本轮用户消息，将图片类 objectKey 转为 image_url
-> LLM 基于本轮附件回答
```

当前边界也很清晰：聊天附件不会自动写入文本知识库，仍需管理员手动把有价值的文本片段导入知识文档；但图片、PDF 页面图和视频关键帧会在 image embedding 启用时写入独立多模态向量库。`agent_runs.attachments_json` 仍只保存附件元数据；完整附件资源和处理文本已经拆到 `agent_run_attachments`、`agent_attachment_segments` 和 `agent_attachment_knowledge_imports`。历史聊天可以打开原始附件、查看派生资源和文本片段，管理员可以手动把有价值的附件内容导入知识库。

下一阶段目标不再是打通基础链路，而是决定是否继续增强多模态质量：例如多图重传数量、基于 `vision_summary` 的 rerank、文本知识片段与视觉资源的融合排序，或图搜图查询。

## 2. 目标和非目标

目标：

1. 已持久化聊天附件的原始文件、派生文件和当前可生成的文本处理结果。
2. 已支持历史会话中查看附件的结构化处理结果，例如文档解析文本、OCR 文本、ASR transcript、视频关键帧资源、PDF 派生页图。
3. 已支持管理员手动将整个附件、单个片段或多个片段转入知识库，并记录导入关系。
4. 后续继续复用现有文档解析、OCR、ASR、视频处理、MinIO 和知识库入库链路，按需要增强多模态检索质量。

非目标：

1. 不把所有聊天附件自动写入知识库，仍由用户或业务规则确认后沉淀。
2. 不在当前已完成阶段实现复杂多路融合排序或图搜图；当前只完成文搜图与 Agent 主链路召回。
3. 不追求 Word/Excel/PDF 的完整格式化预览。
4. 不把聊天附件处理失败作为 Agent 主流程失败，仍保持非阻塞降级。

## 3. 核心设计原则

### 3.1 聊天附件和知识库资料分层

聊天附件是用户在某次对话里临时上传的上下文，它天然属于某个 `run` 和某个用户。

知识库资料是企业可复用、可检索、可审计的长期内容，它需要更明确的标题、分类、版本、状态和治理规则。

因此不要直接把聊天附件等同于知识库文档。更合理的路径是：

```text
聊天附件持久化
-> 历史查看和审计
-> 用户选择“转入知识库”
-> 创建知识文档版本
-> block -> chunk -> embedding -> Qdrant
```

### 3.2 原始附件、派生附件、文本片段分开存

一个上传附件可能产生多种结果：

```text
原始 PDF
-> PDF 每页文本
-> OCR 文本
-> 派生页面图片
-> 页面图片 Vision 摘要（后续可加）
```

如果继续把这些内容塞进 `attachments_json`，后续会很难查询、展示和复用。建议拆成两层：

1. 附件资源表：记录原始文件和派生文件。
2. 附件内容片段表：记录解析文本、OCR、ASR、摘要等可读内容。

### 3.3 第一版以文本入库为主，多模态向量后置

现有 RAG 主链路是文本 chunk + dense/sparse embedding + Qdrant。当前第一版已经能把文档解析文本、OCR 文本、ASR transcript 等文本片段手动导入知识库，并复用现有文本 RAG 链路。

当前已接入 Vision summary 持久化第一版，把图片、PDF 页面图、视频关键帧变成可审计的文本摘要；image embedding 索引第一版已接入，把图片类资源写入独立向量库；文搜图和 Agent 主链路召回已跑通。视频时间轴检索、图搜图和复杂多路召回融合再后置。

## 4. 推荐数据模型

### 4.1 agent_run_attachments

用于保存某次 Agent run 下的原始附件和派生附件。派生附件使用 `parent_attachment_id` 关联原附件。

```sql
CREATE TABLE agent_run_attachments (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    run_id BIGINT NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    owner_username VARCHAR(64) NOT NULL,

    parent_attachment_id BIGINT NULL,
    source_type VARCHAR(32) NOT NULL DEFAULT 'ORIGINAL',
    source VARCHAR(64),

    file_name VARCHAR(512) NOT NULL,
    content_type VARCHAR(128) NOT NULL,
    modality VARCHAR(32) NOT NULL,
    object_key VARCHAR(1024) NOT NULL,
    file_size BIGINT NOT NULL DEFAULT 0,

    status VARCHAR(32) NOT NULL DEFAULT 'READY',
    error_message TEXT,

    source_index INT,
    timestamp_seconds DOUBLE,
    page_number INT,
    metadata_json TEXT,

    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    INDEX idx_agent_run_attachments_run_id (run_id),
    INDEX idx_agent_run_attachments_conversation_id (conversation_id),
    INDEX idx_agent_run_attachments_owner (owner_username),
    INDEX idx_agent_run_attachments_parent (parent_attachment_id),
    INDEX idx_agent_run_attachments_object_key (object_key(255))
);
```

字段说明：

| 字段 | 说明 |
| --- | --- |
| `run_id` | 附件归属的 Agent run |
| `conversation_id` | 冗余保存会话 ID，方便按会话查附件 |
| `owner_username` | 附件归属用户，用于权限校验 |
| `parent_attachment_id` | 派生附件指向原始附件，例如视频帧、PDF 页面图 |
| `source_type` | `ORIGINAL` / `DERIVED` |
| `source` | 派生来源，例如 `video_frame`、`pdf_page_vision`、`audio_extract` |
| `modality` | `text` / `document` / `image` / `audio` / `video` |
| `object_key` | MinIO 中的对象 key |
| `source_index` | 视频帧序号、PDF 页序号等 |
| `timestamp_seconds` | 视频帧或音频片段时间点 |
| `page_number` | PDF 或文档页码 |
| `metadata_json` | 预留扩展字段，例如图片尺寸、抽帧策略、OCR 置信度统计 |

### 4.2 agent_attachment_segments

用于保存附件处理后产生的可读文本片段。一个附件可以有多个 segment。

```sql
CREATE TABLE agent_attachment_segments (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    attachment_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    owner_username VARCHAR(64) NOT NULL,

    segment_type VARCHAR(64) NOT NULL,
    title VARCHAR(512),
    content MEDIUMTEXT NOT NULL,
    char_count INT NOT NULL DEFAULT 0,
    sort_order INT NOT NULL DEFAULT 0,

    page_number INT,
    timestamp_start_seconds DOUBLE,
    timestamp_end_seconds DOUBLE,
    confidence DOUBLE,
    metadata_json TEXT,

    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    INDEX idx_agent_attachment_segments_attachment_id (attachment_id),
    INDEX idx_agent_attachment_segments_run_id (run_id),
    INDEX idx_agent_attachment_segments_conversation_id (conversation_id),
    INDEX idx_agent_attachment_segments_owner (owner_username),
    FULLTEXT INDEX ft_agent_attachment_segments_content (content)
);
```

常见 `segment_type`：

| 类型 | 来源 |
| --- | --- |
| `parsed_text` | TXT、MD、DOCX、XLSX、CSV、文本型 PDF 解析结果 |
| `ocr_text` | 图片 OCR 或扫描 PDF 页 OCR |
| `asr_transcript` | 音频或视频音轨转写 |
| `video_frame_note` | 视频关键帧说明，第一版可先只记录帧信息，后续接 Vision summary |
| `pdf_page_text` | PDF 按页文本或 OCR 文本 |
| `vision_summary` | 后续由视觉模型生成的图片/页面摘要 |

### 4.3 agent_attachment_knowledge_imports

用于记录某个附件或 segment 是否已经转入知识库，避免重复导入并方便审计。

```sql
CREATE TABLE agent_attachment_knowledge_imports (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    run_id BIGINT NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    owner_username VARCHAR(64) NOT NULL,
    attachment_id BIGINT NOT NULL,
    segment_id BIGINT NOT NULL,
    knowledge_document_id BIGINT NOT NULL,
    knowledge_document_version_id BIGINT,
    import_mode VARCHAR(32) NOT NULL,
    import_scope VARCHAR(32) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    INDEX idx_agent_attachment_imports_run_id (run_id),
    INDEX idx_agent_attachment_imports_attachment_id (attachment_id),
    INDEX idx_agent_attachment_imports_segment_id (segment_id),
    INDEX idx_agent_attachment_imports_document_id (knowledge_document_id),
    INDEX idx_agent_attachment_imports_owner (owner_username)
);
```

当前实现会在导入成功后按 segment 写入关系记录。整体附件导入和多片段导入会产生多条记录，便于附件详情页逐个片段展示“已导入到哪个文档/版本”。

## 5. 后端流程设计

### 5.1 上传并提交 Agent run

当前流程：

```text
AgentRunController.submitWithAttachments
-> AgentChatAttachmentService.parseAndStore(files)
-> 返回 List<AgentChatAttachment>
-> AgentRunService.submitRun(...)
-> agent_runs.attachments_json 保存附件元数据
```

改造后建议：

```text
AgentChatAttachmentService.parseAndStore(files)
-> 继续保存 MinIO 原始文件和派生文件
-> 继续返回 List<AgentChatAttachment> 给本轮 ai-service 使用
-> 同时构建 PendingAttachmentPersistence 对象

AgentRunService.submitRun(...)
-> 先创建 agent_runs，拿到 runId
-> 将附件资源和内容片段写入 agent_run_attachments / agent_attachment_segments
-> attachments_json 继续保存轻量元数据，兼容现有前端和接口
```

这里有一个实现细节：当前 `parseAndStore` 在创建 run 之前执行，因此当时还没有 `runId`。可以有两种处理方式：

方案 A：保留当前顺序，`parseAndStore` 返回 richer DTO，`submitRun` 拿到 runId 后再落附件表。

方案 B：先创建 run，再处理附件。这样附件处理失败会影响 run 创建流程，需要重新设计错误状态。

推荐方案 A。它改动更小，也能保持当前“附件解析失败直接阻止提交，Agent run 不创建”的用户体验。

### 5.2 查询历史附件详情

新增接口建议：

```text
GET /api/agent/runs/{runId}/attachments
GET /api/agent/runs/{runId}/attachments/{attachmentId}
GET /api/agent/runs/{runId}/attachments/{attachmentId}/segments
```

用途：

1. 历史聊天点击附件时展示完整处理结果。
2. 前端可以展示 OCR/ASR/解析文本，而不是重新解析文件。
3. 后续转入知识库时选择附件整体或部分 segment。

### 5.3 转入知识库

新增接口建议：

```text
POST /api/agent/runs/{runId}/attachments/{attachmentId}/import-to-knowledge
POST /api/agent/runs/{runId}/attachments/segments/{segmentId}/import-to-knowledge
```

请求示例：

```json
{
  "title": "会议录音整理：支付系统排障复盘",
  "category": "SRE",
  "importScope": "ALL_SEGMENTS"
}
```

转入流程：

```text
校验 run/attachment/segment 属于当前用户
-> 拼装 ParsedDocument 或 ParsedDocumentBlock
-> 调用现有 KnowledgeDocumentService 上传/创建版本能力
-> 进入 block -> chunk -> embedding -> Qdrant
-> 写入 agent_attachment_knowledge_imports
```

当前已支持两种转入方式：创建新知识文档，或选择已有知识文档并导入为新版本。导入为新版本时会复用现有版本治理链路，新版本索引成功后自动成为当前激活版本。

## 6. 前端流程设计

### 6.1 历史附件详情

用户在聊天历史中点击附件后，前端可以展示：

```text
附件名 / 类型 / 大小 / 状态
原始文件预览或下载
处理结果：
  - 文档解析文本
  - OCR 文本
  - ASR transcript
  - PDF 页文本
  - 视频关键帧列表
派生资源：
  - PDF 页面图
  - 视频关键帧
操作：
  - 转入知识库
```

当前已经有 PDF 浏览器预览、DOCX 文本预览和附件详情弹层。附件详情弹层已能展示文本预览、派生图片列表和“加入知识库”按钮。

### 6.2 转入知识库交互

当前已实现人工选择中的转入闭环：

```text
打开附件详情
-> 选择整个附件、单个文本片段或多个文本片段
-> 点击“导入整个附件”“导入此片段”或“导入选中”
-> 选择“创建新文档”并编辑标题/分类，或选择“追加为新版本”并指定已有知识文档
-> 提交
-> 后端创建知识文档或创建已有文档新版本并索引
```

这样比自动入库更稳，因为聊天附件可能包含临时截图、隐私信息、低质量 OCR 噪声或用户随手上传的非知识材料。

后续可继续增强：记录导入关系，避免重复导入。

## 7. 与现有 RAG 链路的关系

第一版转入知识库后，仍走现有文本 RAG 链路：

```text
agent_attachment_segments.content
-> ParsedDocumentBlock
-> KnowledgeChunkService block-aware chunk
-> embedding dense/sparse
-> Qdrant hybrid search
-> reranker
-> Agent answer
```

优势：

1. 不需要重新设计 Qdrant collection。
2. 不需要马上引入图片向量或视频向量。
3. OCR、ASR、Vision summary 都可以作为文本知识被召回。

局限：

1. 图片本身不能按视觉相似度检索。
2. 视频只能检索 transcript 或摘要，不能直接检索某一帧画面语义。
3. OCR 质量会影响知识库质量，需要人工确认或清洗。

## 8. 推荐实施阶段

### 阶段 A：附件持久化表和落库

目标：保存原始附件、派生附件和处理文本。

任务：

1. 新增 `agent_run_attachments` 和 `agent_attachment_segments` 表。
2. 新增实体、Mapper、Service。
3. 改造 `AgentRunService.submitRun`，在 run 创建后落附件表。
4. 保留 `agent_runs.attachments_json` 作为轻量兼容字段。
5. 增加查询接口，前端暂时不用也可以先验证接口返回。

验收：

1. 上传 TXT/DOCX/PDF/图片/音频/视频后，附件资源和内容片段能写入数据库。
2. 原始附件和派生附件能通过 run 权限校验查询。
3. Agent 本轮问答行为不变。

### 阶段 B：历史附件详情页

目标：让用户能看到附件处理结果。

任务：

1. 前端点击附件打开详情弹层。
2. 展示原始文件入口、派生图片、OCR/ASR/解析文本。
3. 对长文本做折叠或分页。

验收：

1. 历史图片仍可内嵌展示。
2. 文档、图片、音频、视频附件都能看到处理状态和文本结果。
3. 不需要重新解析原始文件。

### 阶段 C：手动转入知识库

目标：把有价值的附件内容沉淀为长期知识。

当前第一版已完成：

1. 后端新增整体附件、单片段和多片段 import-to-knowledge 接口。
2. 前端在附件详情弹层提供“导入整个附件”“导入此片段”和“导入选中”按钮。
3. 前端导入前会弹出确认表单，支持创建新文档时编辑标题/分类，也支持选择已有文档追加为新版本。
4. 复用现有 KnowledgeDocumentService 创建知识文档、创建新版本和索引。
5. 导入成功后写入 `agent_attachment_knowledge_imports`，附件详情接口返回每个 segment 的真实导入状态。
6. 导入前会检查本次范围内是否已有导入关系；如果有，直接拒绝整个导入请求。

当前结果：

1. Vision summary segment 已通过联调，图片、PDF 页面派生图、视频关键帧等非文本内容会先以文本摘要沉淀为可查看片段。
2. Image embedding 和多模态索引已接入，图片、PDF 页面派生图、视频关键帧可通过文搜图召回。
3. 后续如果需要更严格治理，再补导入历史列表和更细粒度的审计展示。

验收：

1. 选择某个聊天附件后可以将其全部文本片段导入知识库。
2. 选择某个聊天附件文本片段后可以创建知识库文档。
3. 选择已有知识文档后可以导入为新版本，并在版本治理链路中看到该版本。
4. 后续 Agent 问答能通过 RAG 召回该附件沉淀的内容。

### 阶段 D：多模态知识库增强第一版

目标：从“文本化多模态”升级到可被 Agent 召回的多模态知识检索。

当前完成情况：

1. Vision summary：图片、PDF 页面派生图、视频关键帧自动生成摘要，并作为 `vision_summary` segment 持久化。当前代码第一版已接入并已通过真实联调验证。
2. 文本 RAG 复用：允许管理员把 `vision_summary` segment 导入知识库，先复用现有 chunk、dense/sparse embedding 和 Qdrant 检索链路。
3. Image embedding：对图片/关键帧做 image-text embedding，当前索引第一版已接入并通过联调。
4. 文搜图召回：文本 query 可召回历史图片、PDF 页面派生图和视频关键帧；Agent 路由为 `multimodal` 或 `both` 时会把命中资源的 `vision_summary` 加入回答上下文。
5. 命中图片重传：配置启用时，Agent 会把少量命中图片重新作为 `image_url` 发给 Vision LLM，让模型不只依赖摘要文本。

复杂检索融合、图搜图、专门的多模态 rerank 和更细的引用定位仍后置。

## 9. 推荐优先级

阶段 A/B/C/D 第一版已经完成。接下来不建议继续堆基础链路，而是按实际问题选择是否增强多模态质量。

可选方向：

1. 多图重传数量和上下文大小调优，避免一次召回太多图片拖慢回答。
2. 基于 `vision_summary` 或图文向量相似度的 rerank，提高视觉资源排序质量。
3. 文本知识片段和视觉资源的统一候选选择，只在 `both` 场景出现来源冲突或上下文过长时再做。
4. 图搜图查询，适合后续需要“用一张图片找相似历史图片”的场景。

## 10. 当前结论

WorkPilot 当前多模态知识库第一版已经形成闭环：

```text
聊天附件持久化
-> 附件处理结果可查看
-> 手动转入知识库
-> 复用现有文本 RAG
-> Vision summary 文本化沉淀
-> image embedding 索引
-> 文搜图多模态向量检索
-> Agent 召回历史视觉资源
-> 命中图片可重传给 Vision LLM
```

这条路径已经满足当前学习和功能验证目标：先保证可追踪、可审计、可控入库，再让视觉资源进入 Agent 召回链路。后续重点不再是“能不能跑通”，而是“召回质量、排序质量和上下文成本是否值得继续优化”。
