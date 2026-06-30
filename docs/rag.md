# RAG 检索链路与演进记录

## 1. 文档目的

本文档记录 WorkPilot 当前 RAG 实现、核心概念、质量评估方法和后续演进方向。

RAG 是 Retrieval-Augmented Generation 的缩写，即“检索增强生成”。它的核心思想是：先从企业知识库检索与用户问题相关的知识片段，再将片段提供给大模型生成回答。这样可以降低模型编造内容的概率，并提供可追踪的引用来源。

## 2. 当前职责边界

### backend

后端仍然是文档上传、版本管理和索引写入的系统入口：

```text
首次上传 .txt / .md 文件
-> 保存原始文件到 MinIO
-> 创建 knowledge_documents 主记录
-> 创建 knowledge_document_versions v1
-> 解析文本并按版本切分 chunk
-> 调用 embedding
-> 写入 Qdrant
-> 激活 v1

上传新版本
-> 根据路径中的 documentId 找到原文档
-> 创建递增 version_no 的新版本
-> 按新版本内容切分和索引
-> 激活新版本，归档旧版本

版本与文档状态治理
-> 查看同一文档的版本历史
-> 回滚激活历史 INDEXED / ARCHIVED 版本
-> 软删除非当前激活版本
-> 停用 / 启用 / 软删除主文档并同步 Qdrant payload
```

问答阶段固定由 ai-service 执行检索。backend 不再在 Agent 对话前检索知识片段，也不会向
`/agent/chat` 传递 `knowledge_context`。

### ai-service

AI 服务负责问答阶段的 RAG 检索、检索路由、版本过滤、结果过滤、rerank 和 prompt 拼装：

```text
用户问题
-> 判断是否需要检索知识库
-> 根据最近对话历史改写独立检索问题
-> dense/sparse query embedding
-> Qdrant dense + sparse prefetch
-> active version filter
-> RRF fusion 混合召回
-> 向量阈值过滤
-> rerank provider
-> TopN 知识片段
-> 提供给回答 LLM
```

## 3. 当前完整链路

### 3.1 文档管理与索引链路

首次上传：

```text
web 上传文档
-> backend /api/knowledge/documents/upload
-> MinIO 保存原文件
-> MySQL 保存 knowledge_documents 主记录
-> MySQL 保存 knowledge_document_versions v1
-> 文本解析
-> 文本切分为 knowledge_chunks，写入 document_version_id
-> dense/sparse embedding
-> Qdrant upsert named vectors
-> version 状态更新为 INDEXED
-> document.active_version_id 指向 v1
-> Qdrant v1 payload 标记 isActiveVersion=true
```

上传新版本：

```text
web 在文档列表选择某个 document.id
-> backend /api/knowledge/documents/{id}/versions
-> MinIO 保存新版本原文件
-> MySQL 新增 knowledge_document_versions v{n+1}
-> 按新版本内容重新切分 chunk
-> dense/sparse embedding
-> Qdrant upsert 新版本 vectors
-> 新版本状态更新为 INDEXED
-> knowledge_documents.active_version_id 指向新版本
-> 旧版本状态更新为 ARCHIVED
-> Qdrant 同一 documentId 下旧点 isActiveVersion=false
-> Qdrant 新版本点 isActiveVersion=true
```

这里的文档身份不靠文件名或标题自动判断，而是靠 `knowledge_documents.id`。前端列表拿到后端返回的文档 ID 后，在上传新版本时把 ID 放到路径里。

当前前端已支持打开文档详情面板，查看版本历史、指定版本 chunk 内容，通过版本差异对比查看新增、删除、变更和未变更的切片摘要，可对 `INDEX_FAILED` 版本发起重试索引，也可对已软删除文档或 `DELETED` 版本执行手动物理清理。

当前核心表关系：

```text
knowledge_documents 1
  -> N knowledge_document_versions
      -> N knowledge_chunks
```

Qdrant point payload 当前包含：

```text
documentId
documentVersionId
versionNo
documentTitle
fileName
documentStatus
versionStatus
isActiveVersion
chunkId
chunkIndex
chunkType
sectionTitle
headingPath
content
charCount
startOffset
endOffset
prevChunkIndex
nextChunkIndex
```

当前 Qdrant collection 为 `workpilot_knowledge_chunks_hybrid`，使用 named vectors 保存：

```text
dense  稠密向量，用于语义召回
sparse 稀疏向量，用于关键词 / BM25 风格召回
```

重要约束：旧版本的 MySQL 记录、chunk、Qdrant 向量和 MinIO 文件默认保留，但旧版本不会参与默认问答检索。非当前激活版本可以软删除；主文档停用会让该文档所有向量退出默认检索，重新启用后恢复当前激活版本；主文档软删除会把主记录隐藏，并将全部历史版本和 Qdrant payload 标记为 `DELETED`。

### 3.2 问答检索链路

LangGraph 首先执行 `decide_retrieval_node`：

```text
最近精简对话历史 + 当前用户问题
-> 最近知识片段
-> 调用结构化 LLM 判断是否需要检索企业知识库，或是否可以复用最近知识片段
```

典型判断：

| 问题 | 是否进入知识库检索 |
|---|---|
| 支付成功但订单状态未更新怎么办 | 是 |
| 临时权限最长可申请多少天 | 是 |
| 现在北京几点 | 否，交给时间工具 |
| 你好 | 否 |
| Python 装饰器是什么 | 否 |

如果同一会话上一轮已经检索到 `recent_knowledge_context`，AI 服务会在 `decide_retrieval_node`
里判断这些片段是否足够回答当前追问。判断足够时，会直接复用最近片段；
判断不足、判断失败或关闭 `RAG_CONTEXT_REUSE_ENABLED` 时，才继续执行 query rewrite、embedding 和 Qdrant 检索。

Agent 响应的 `steps` 会返回本轮检索观测字段：

```text
retrieval_route=search|skip|reuse_recent
retrieval_reason=...
retrieval_query=...
retrieval_error=...
```

这些字段用于前端联调和排查多轮追问时是否重复检索。

需要检索时，LangGraph 会继续执行 `rewrite_retrieval_query_node`：

```text
历史：临时权限怎么申请？
追问：最长可以申请几天？
改写：临时权限最长可以申请几天？
```

改写后的 `retrieval_query` 会用于 embedding、Qdrant 和 rerank。关闭 rewrite、没有历史或改写失败时，
会降级为本轮用户原始问题。

### 3.3 Native hybrid 召回

AI 服务通过：

```text
app/rag/embedding_client.py
app/rag/vector_store.py
app/rag/retrieval.py
```

执行：

```text
retrieval_query
-> dense embedding
-> sparse embedding
-> Qdrant query_points
-> dense / sparse prefetch
-> RRF fusion
-> raw_results
```

`raw_results` 表示 Qdrant 混合召回后的 TopK 候选片段。
问答阶段检索 Qdrant 时会固定加版本过滤：

```text
isActiveVersion = true
documentStatus = ACTIVE
versionStatus = INDEXED
```

因此旧版本、停用文档或已删除文档即使仍保留在 Qdrant 中，也不会进入默认 RAG 召回结果。

当前实现使用 Qdrant 官方 native hybrid search：索引阶段写入 dense 和 sparse 两类 named vectors，查询阶段同时构造 dense query 与 sparse query，再用 Qdrant 的 RRF fusion 合并候选。这样不再依赖 ai-service 本地手写关键词匹配作为正式链路。

### 3.4 向量阈值过滤

检索结果会执行：

```python
item.score is not None and item.score >= RAG_SCORE_THRESHOLD
```

得到：

```text
filtered_results
```

向量阈值是一种检索后处理手段，用于过滤明显不相关的片段。它不是更复杂的检索算法，也不能替代 rerank。

当前本地评估使用：

```text
RAG_SCORE_THRESHOLD=0.5
```

### 3.5 Rerank provider

当前通过：

```text
app/rag/reranker.py
```

当前支持两种 provider：

```text
llm    使用现有 LLM 对候选片段结构化评分
model  使用本地 BAAI/bge-reranker-v2-m3 对 query-passage 成对打分
```

LLM rerank 处理流程：

```text
用户问题 + 候选片段原文
-> 结构化评分
-> rerankScore
-> 过滤低分片段
-> 按 rerankScore 降序排序
-> 取 TopN
```

model rerank 处理流程：

```text
用户问题 + 候选片段元数据/正文
-> 本地 reranker 模型打分
-> 按 rerankScore 降序排序
-> 取 TopN
```

model rerank 不使用固定分数阈值过滤。原因是 cross-encoder reranker 在不同问题上的分数分布差异较大，直接复用 LLM rerank 的 `0.5` 阈值会导致一些有效候选被全部过滤。当前策略是排序后取前 `RAG_RERANK_TOP_N` 个。

最终结果为：

```text
final_results
```

重要设计：rerank 直接处理 `raw_results`，而不是只处理 `filtered_results`。这样可以恢复“向量分数较低，但实际能够回答问题”的片段。

如果 rerank 调用失败，线上链路会降级为：

```text
filtered_results[:RAG_RERANK_TOP_N]
```

## 4. 配置项

```text
RAG_TOP_K=5
RAG_SCORE_THRESHOLD=0.65
RAG_RERANK_ENABLED=true
RAG_RERANK_PROVIDER=model
RAG_RERANK_MODEL=BAAI/bge-reranker-v2-m3
RAG_RERANK_MODEL_PATH=D:\models\bge-reranker-v2-m3
RAG_RERANK_PASSAGE_MAX_CHARS=1200
RAG_RERANK_TOP_N=3
RAG_RERANK_SCORE_THRESHOLD=0.5
RAG_QUERY_REWRITE_ENABLED=true
RAG_QUERY_REWRITE_HISTORY_LIMIT=5
```

这些 AI Service runtime 参数统一写入 `ai-service/.env`。根目录 `.env` 用于 Docker Compose 和后端，
AI Service 不再从根目录读取配置。

含义：

| 配置 | 作用 |
|---|---|
| `RAG_TOP_K` | Qdrant 初始召回候选数量 |
| `RAG_SCORE_THRESHOLD` | 向量相似度过滤阈值 |
| `RAG_RERANK_ENABLED` | 是否开启 rerank |
| `RAG_RERANK_PROVIDER` | rerank provider，支持 `llm` 和 `model` |
| `RAG_RERANK_MODEL` | model rerank 使用的模型名称 |
| `RAG_RERANK_MODEL_PATH` | model rerank 使用的本地模型路径 |
| `RAG_RERANK_PASSAGE_MAX_CHARS` | model rerank 每个候选 passage 的最大字符数 |
| `RAG_RERANK_TOP_N` | rerank 后最多提供给回答 LLM 的片段数量 |
| `RAG_RERANK_SCORE_THRESHOLD` | LLM rerank 最低相关度分数；model rerank 当前不使用该阈值过滤 |
| `RAG_QUERY_REWRITE_ENABLED` | 是否为多轮追问生成独立检索问题 |
| `RAG_QUERY_REWRITE_HISTORY_LIMIT` | query rewrite 最多读取的最近对话轮数 |

与 hybrid search 相关的配置：

| 配置 | 作用 |
|---|---|
| `QDRANT_COLLECTION` | 当前使用 `workpilot_knowledge_chunks_hybrid` |
| `SPARSE_EMBEDDING_MODEL` | sparse embedding 模型，当前为 `Qdrant/bm25` |
| `SPARSE_EMBEDDING_MODEL_PATH` | sparse 模型本地路径，可用于离线加载 |
| `RAG_HYBRID_ENABLED` | 是否启用 Qdrant native hybrid 检索 |

## 5. 向量 score 与 rerankScore

两类分数用途不同：

| 项目 | 向量 `score` | `rerankScore` |
|---|---|---|
| 输入 | query 向量、chunk 向量 | query 原文、chunk 原文 |
| 计算方式 | Cosine 相似度 / RRF 融合分数 | LLM 结构化评分或本地 reranker 模型成对打分 |
| 优势 | 快，适合大规模粗召回 | 精度更高，可纠正语义接近但不能回答问题的片段 |
| 用途 | 召回候选 | 精排、过滤、排序 |

向量召回解决“从大量文档中快速找到可能相关的内容”，rerank 解决“候选中哪几段最适合回答当前问题”。

## 6. 离线评估

评估入口：

```text
ai-service/evaluation/rag_cases.json
ai-service/evaluation/evaluate_rag.py
ai-service/evaluation/rag_results.json
```

运行方式：

```powershell
cd ai-service
python -m evaluation.evaluate_rag
```

当前评估集包含 30 条问题：

```text
24 条明确目标文档问题
1 条知识库无答案问题
若干无需检索、工具路由、联网搜索和多轮 query rewrite 问题
```

报告会记录三层结果：

```text
rawHits             Qdrant 原始 TopK
vectorFilteredHits  向量阈值过滤结果
finalHits           rerank 后最终结果
retrievalQuery      query rewrite 后用于检索的问题
```

主要指标：

| 指标 | 含义 |
|---|---|
| `routeAccuracy` | 检索路由准确率 |
| `rawExpectedDocumentHitRate` | 目标文档是否进入 Qdrant TopK |
| `filteredExpectedDocumentHitRate` | 目标文档是否通过向量阈值 |
| `finalExpectedDocumentHitRate` | 目标文档是否进入最终 rerank 结果 |
| `filteredOutAllResultCases` | Qdrant 有候选，但全部被向量阈值过滤 |
| `rerankedButNoResultCases` | rerank 后没有任何片段 |
| `queryRewriteAccuracy` | 多轮改写结果是否包含用例声明的关键语义词 |

## 7. 当前评估结论

native hybrid + model rerank 的最近一次评估结果：

```text
totalCases                         30
routeAccuracy                     100.00%
rawExpectedDocumentHitRate        100.00%
filteredExpectedDocumentHitRate   100.00%
finalExpectedDocumentHitRate      100.00%
rawExpectedHeadingHitRate         100.00%
filteredExpectedHeadingHitRate    100.00%
finalExpectedHeadingHitRate       100.00%
finalExpectedKeywordsHitRate       76.00%
queryRewriteAccuracy               75.00%
falseRetrievalCases                 0
retrievedButNoResultCases           0
filteredOutAllResultCases           0
rerankedButNoResultCases            0
```

说明：

1. native hybrid 链路已能完整跑通：索引、检索、model rerank、引用展示均通过前后端联调。
2. 两个明显误路由修正后，路由准确率已恢复到 `100%`。
3. 文档命中和标题命中均为 `100%`，说明当前主要瓶颈不在 Qdrant 原始召回层。
4. keyword 指标仍有未满分项，主要集中在多意图问题、否定问法和 expected miss 用例；其中部分是评估关键词精确匹配偏严格。
5. query rewrite 未满分项为 `rewrite-account-lock-duration`，当前改写“员工账号连续输错五次密码后多久会恢复？”语义可用，但没有命中期望词“锁定”，更接近评估口径问题。

## 8. 当前实现的取舍

当前保留 LLM rerank，同时默认实验路线已经切到本地 model rerank。

LLM rerank 的优点：

- 可以通过结构化输出直观看到评分结果。
- 更容易处理复杂比较、否定问法和需要解释评分依据的问题。

model rerank 的优点：

- 延迟更低。
- 单次成本更低。
- 评分更稳定。
- 更适合批量候选片段。

当前 model rerank 使用 `BAAI/bge-reranker-v2-m3`。它不是用固定阈值判断“是否相关”，而是对候选片段做相对排序后取 TopN。后续如果需要更强的复杂问题理解，可以继续评估 Cohere Rerank、Jina Reranker、本地 Cross Encoder 或 LLM fallback 混合策略。

## 9. 后续扩展方向

LangGraph 短期记忆已经接入 Redis checkpointer，并已接入 LLM 输入窗口裁剪和较早消息摘要。RAG 第一轮增强已经覆盖切片、metadata、hybrid search 和 model rerank。文档治理当前已完成文档详情、版本历史、版本 chunk 查看、版本差异对比、索引失败重试、回滚、版本软删除、主文档停用/启用/软删除和手动物理清理，默认检索能够保证“只查当前有效知识”。

### 短期

1. 新增知识库文档解析抽象，优先支持 `.pdf` / `.docx` 文本提取。
2. 保持解析后的文本继续复用现有 chunk、embedding、Qdrant 和引用展示链路。
3. 记录检索总耗时、embedding 耗时、Qdrant 耗时和 rerank 耗时。

### 中期

1. 增加 `.xlsx/.csv` 表格文档支持，将表格结构转换为可检索文本。
2. 增加聊天附件能力，支持本轮对话携带文件或图片。
3. 对多意图和对比型问题引入 query decomposition，分别检索后合并证据。
4. 对候选片段去重，减少同一文档重复内容。
5. 增加 context compression，控制传入回答 LLM 的 Token。

### 暂缓

1. 单独 category filter 暂缓。
2. 权限感知检索暂缓，等业务权限模型更稳定后再推进。
3. 自动定时物理清理后续再升级，当前保留管理员手动清理。
