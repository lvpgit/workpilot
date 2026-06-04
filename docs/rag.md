# RAG 检索链路与演进记录

## 1. 文档目的

本文档记录 WorkPilot 当前 RAG 实现、核心概念、质量评估方法和后续演进方向。

RAG 是 Retrieval-Augmented Generation 的缩写，即“检索增强生成”。它的核心思想是：先从企业知识库检索与用户问题相关的知识片段，再将片段提供给大模型生成回答。这样可以降低模型编造内容的概率，并提供可追踪的引用来源。

## 2. 当前职责边界

### backend

后端仍然是文档上传和索引写入的系统入口：

```text
上传 .txt / .md 文件
-> 保存原始文件到 MinIO
-> 解析文本
-> 切分 chunk
-> 调用 embedding
-> 写入 Qdrant
-> 更新 MySQL 文档与 chunk 状态
```

问答阶段固定由 ai-service 执行检索。backend 不再在 Agent 对话前检索知识片段，也不会向
`/agent/chat` 传递 `knowledge_context`。

### ai-service

AI 服务负责问答阶段的 RAG 检索、检索路由、结果过滤、rerank 和 prompt 拼装：

```text
用户问题
-> 判断是否需要检索知识库
-> 根据最近对话历史改写独立检索问题
-> query embedding
-> Qdrant TopK 向量召回
-> 向量阈值过滤
-> LLM rerank
-> TopN 知识片段
-> 提供给回答 LLM
```

## 3. 当前完整链路

### 3.1 文档索引链路

```text
web 上传文档
-> backend /api/knowledge/documents/upload
-> MinIO 保存原文件
-> MySQL 保存 knowledge_documents
-> 文本解析
-> 文本切分为 knowledge_chunks
-> embedding
-> Qdrant upsert point
-> 文档状态更新为 INDEXED
```

Qdrant point payload 当前包含：

```text
documentId
documentTitle
fileName
chunkId
chunkIndex
content
charCount
```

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

### 3.3 向量召回

AI 服务通过：

```text
app/rag/embedding_client.py
app/rag/vector_store.py
app/rag/retrieval.py
```

执行：

```text
retrieval_query
-> embedding 向量
-> Qdrant query_points
-> Cosine 相似度排序
-> raw_results
```

`raw_results` 表示 Qdrant 原始 TopK 候选片段。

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

### 3.5 LLM rerank

当前通过：

```text
app/rag/reranker.py
```

使用现有 LLM 对 Qdrant 原始 TopK 逐片段评分：

```text
用户问题 + 候选片段原文
-> 结构化评分
-> rerankScore
-> 过滤低分片段
-> 按 rerankScore 降序排序
-> 取 TopN
```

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
| `RAG_RERANK_ENABLED` | 是否开启 LLM rerank |
| `RAG_RERANK_TOP_N` | rerank 后最多提供给回答 LLM 的片段数量 |
| `RAG_RERANK_SCORE_THRESHOLD` | rerank 最低相关度分数 |
| `RAG_QUERY_REWRITE_ENABLED` | 是否为多轮追问生成独立检索问题 |
| `RAG_QUERY_REWRITE_HISTORY_LIMIT` | query rewrite 最多读取的最近对话轮数 |

## 5. 向量 score 与 rerankScore

两类分数用途不同：

| 项目 | 向量 `score` | `rerankScore` |
|---|---|---|
| 输入 | query 向量、chunk 向量 | query 原文、chunk 原文 |
| 计算方式 | Cosine 相似度 | LLM 对回答相关性的结构化判断 |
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

当前评估集包含 25 条问题：

```text
15 条明确目标文档问题
1 条知识库无答案问题
4 条无需检索的问题
4 条多轮 query rewrite 问题
1 条多轮话题切换问题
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

接入 query rewrite 后的评估结果：

```text
routeAccuracy                    100%
rawExpectedDocumentHitRate       100%
filteredExpectedDocumentHitRate   78.95%
finalExpectedDocumentHitRate      94.74%
queryRewriteAccuracy             100%
falseRetrievalCases               0
rerankedButNoResultCases          1
```

说明：

1. 当前 Qdrant TopK 已经能够召回所有目标文档，召回不是主要瓶颈。
2. 固定向量阈值会误删部分有效片段。
3. LLM rerank 能够恢复低向量分但真正相关的文档，并纠正部分错排。
4. 4 条多轮追问都成功保留必要上下文，并命中目标文档。
5. 无答案问题“公司的会议室预订规则是什么？”经过 rerank 后返回空结果，符合预期。

唯一未命中项：

```text
问题：生产故障恢复以后是不是就可以直接关闭工单？
最终命中：sample-knowledge-ticket-flow.md
```

这不是明显错误。旧工单文档也包含“问题修复并完成验证后，应将状态改为 RESOLVED；业务方确认无误后，应将状态改为 CLOSED”，能够回答问题。后续可以将该文档加入允许命中的期望文档列表。

## 8. 当前实现的取舍

当前 rerank 使用通用 LLM，适合学习和验证底层逻辑：

- 无需新增第三方服务密钥。
- 可以通过结构化输出直观看到评分结果。
- 可快速验证 rerank 对质量的提升。

但企业生产环境通常会替换为专用 rerank 模型：

- 延迟更低。
- 单次成本更低。
- 评分更稳定。
- 更适合批量候选片段。

可选方向包括 Cohere Rerank、Jina Reranker、本地 Cross Encoder 或其他兼容服务。

## 9. 后续扩展方向

LangGraph 短期记忆已经接入 Redis checkpointer，并已接入 LLM 输入窗口裁剪和较早消息摘要。
接下来需要用 Redis 和前端真实长对话验证治理效果。本节的 context compression 是 RAG 侧配套优化：
减少提供给回答 LLM 的重复或低价值知识片段。
通用对话上下文治理参见：

```text
docs/langgraph-memory.md
```

### 短期

1. 扩充评估集到 50 至 100 条真实业务问题。
2. 调整唯一未命中项的评估标注。
3. 记录检索总耗时、embedding 耗时、Qdrant 耗时和 rerank 耗时。
4. 评估不同 `RAG_TOP_K`、`RAG_RERANK_TOP_N` 和阈值组合。

### 中期

1. 将通用 LLM rerank 替换为专用 rerank 模型。
2. 增加 metadata filter：租户、部门、文档状态、知识库范围。
3. 增加 BM25 或关键词检索，与向量召回组成混合检索。
4. 对候选片段去重，减少同一文档重复内容。
5. 增加 context compression，控制传入回答 LLM 的 Token。

### 长期

1. 增加权限感知检索，避免返回用户无权查看的知识片段。
2. 建立线上检索反馈闭环，记录用户采纳、工单创建和人工纠正结果。
3. 将评估集纳入 CI，监控检索质量回归。
