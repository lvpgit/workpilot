# Reranker 微调实验计划

## 1. 实验目的

本实验用于学习并跑通一次完整的 reranker 微调流程。

目标不是立刻训练出生产级模型，而是掌握以下内容：

```text
如何定义 reranker 微调任务
如何构造 positive / negative / hard negative 样本
如何训练一个本地 reranker checkpoint
如何把微调后的模型接回 RAG 链路
如何用离线评估判断是否真的变好
```

当前 WorkPilot 已经接入 `BAAI/bge-reranker-v2-m3` 作为本地 model rerank。下一步是在它的基础上，尝试用 WorkPilot 企业知识库样本做小规模微调。

## 2. 任务定义

Reranker 的任务是：

```text
输入：query + candidate chunk
输出：相关性分数或排序结果
```

在 RAG 链路中，它位于召回之后：

```text
用户问题
-> Qdrant native hybrid 召回 TopK
-> reranker 对候选片段重新排序
-> final TopN
-> 回答 LLM
```

微调希望模型更擅长判断：

```text
这个 chunk 是否能够直接回答当前问题？
这个 chunk 是否只是主题相关但不能回答？
多意图问题下，哪些 chunk 应该一起进入最终上下文？
```

## 3. 基础模型

第一轮基础模型：

```text
BAAI/bge-reranker-v2-m3
```

本地路径：

```text
D:\models\bge-reranker-v2-m3
```

选择它的原因：

- 已经在 WorkPilot 当前链路中接入。
- 支持中文和多语言场景。
- 是专门用于 query-passage 成对打分的 reranker。
- 当前离线评估已证明它可以替代 LLM rerank，并保持文档命中和标题命中为 `100%`。

## 4. 数据来源

第一轮不引入人工标注平台，先从现有离线评估数据构造训练样本。

输入文件：

```text
ai-service/evaluation/rag_cases.json
ai-service/evaluation/rag_results_reranker.json
```

可利用的信息：

| 字段 | 用途 |
|---|---|
| `query` | 用户问题 |
| `retrievalQuery` | query rewrite 后实际用于检索的问题 |
| `expected_documents` | 判断文档级 positive |
| `expectedHeadingPaths` | 判断章节级 positive |
| `expectedKeywords` | 辅助判断关键事实 |
| `rawHits` | hybrid 召回候选，可构造 positive / negative |
| `finalHits` | 当前 reranker 排序结果，可用于对比 |

## 5. 样本格式

第一轮建议使用 pairwise 格式：

```json
{
  "query": "临时权限最长可以申请多少天？",
  "positive": "临时权限应设置明确的失效时间，原则上不超过三十天。",
  "negative": "员工离职时，账号会在离职生效日自动停用。",
  "caseId": "temporary-permission-duration",
  "positiveChunkId": 81,
  "negativeChunkId": 82
}
```

pairwise 的含义是：

```text
同一个 query 下，positive 的分数应该高于 negative。
```

后续也可以扩展为 pointwise：

```json
{
  "query": "临时权限最长可以申请多少天？",
  "passage": "临时权限应设置明确的失效时间，原则上不超过三十天。",
  "label": 1
}
```

## 6. Positive 构造规则

候选 chunk 满足以下任一条件，可以作为 positive：

1. `fileName` 命中 `expected_documents`。
2. `headingPath` 或 `sectionTitle` 命中 `expectedHeadingPaths` / `expectedHeadingTerms`。
3. `preview` 或 `content` 包含足够多 `expectedKeywords`。

第一轮建议保守一些：

```text
优先使用 expected document + expected heading 同时命中的 chunk 作为 positive。
```

这样可以减少脏标签。

## 7. Negative 构造规则

negative 是不能回答问题的候选片段。

来源包括：

1. `rawHits` 中未命中 expected document 的 chunk。
2. 命中文档但章节明显不相关的 chunk。
3. 其他 case 的 positive chunk 随机采样。

普通 negative 示例：

```text
query：临时权限最长可以申请多少天？
negative：电子普通发票通常会发送到申请邮箱。
```

普通 negative 太容易，模型很快就能学会。真正有价值的是 hard negative。

## 8. Hard Negative 构造规则

hard negative 是“看起来相关，但不能直接回答问题”的片段。

例如：

```text
query：支付超时和重复扣款的处理流程有什么区别？
hard negative：退款长时间处理中
```

它们主题接近，但不能回答当前问题。

第一轮 hard negative 可以从 `rawHits` 中构造：

```text
被 hybrid 召回
但未命中 expected heading
或不包含 expected keywords
或在人工检查中不能回答问题
```

hard negative 对 reranker 微调很重要，因为它能让模型学会区分：

```text
主题相关
和
能够回答
```

## 9. 数据切分

第一轮数据量会很小，因此切分要避免泄漏。

建议按 caseId 切分：

```text
train：70%
eval：30%
```

不要把同一个 case 的样本同时放进 train 和 eval，否则评估会偏乐观。

输出文件：

```text
ai-service/fine_tuning/data/reranker_train.jsonl
ai-service/fine_tuning/data/reranker_eval.jsonl
```

## 10. 训练工具选择

第一轮优先使用 `FlagEmbedding`，原因是当前基础模型属于 BGE reranker 系列。

可选路线：

| 路线 | 说明 |
|---|---|
| FlagEmbedding | 和 BGE 模型最贴近，适合第一轮 |
| SentenceTransformers | 训练 embedding / cross-encoder 生态成熟 |
| Transformers + PyTorch | 最灵活，但需要写更多训练细节 |
| PEFT / LoRA | 后续学习参数高效微调时再引入 |

第一轮暂不引入 LoRA / QLoRA。

原因：

```text
先理解数据、loss、训练和评估
再学习参数高效微调
```

## 11. 第一轮训练边界

第一轮实验保持小规模：

```text
训练数据：从现有 30 条 rag_cases 派生
训练轮数：1 到 3 epoch
目标：跑通流程，不追求生产效果
输出：一个本地 checkpoint
```

建议输出目录：

```text
D:\models\workpilot-bge-reranker-v2-m3-ft
```

或者项目内临时目录：

```text
ai-service/fine_tuning/outputs/bge-reranker-v2-m3-workpilot
```

如果模型较大或训练慢，可以先只跑极少 step，确认流程可用。

## 12. 评估方式

评估分两层。

### 12.1 Reranker 单独评估

看模型是否把 positive 排在 negative 前面。

指标：

```text
pairwise accuracy
MRR
nDCG
Hit@K
```

### 12.2 RAG 链路评估

把微调后的模型路径配置到 ai-service：

```text
RAG_RERANK_PROVIDER=model
RAG_RERANK_MODEL_PATH=微调后模型路径
```

然后运行：

```powershell
cd ai-service
python -m evaluation.evaluate_rag
```

对比指标：

```text
finalExpectedDocumentHitRate
finalExpectedHeadingHitRate
finalExpectedKeywordsHitRate
rerankedButNoResultCases
```

## 13. 成功标准

第一轮成功标准不是一定要超过原模型，而是：

1. 能生成训练数据。
2. 能完成训练并保存 checkpoint。
3. 能加载微调后的模型。
4. 能跑通 RAG 评估。
5. 能解释指标变化。

如果指标下降，也不算失败。微调学习的重点是理解：

```text
数据是否太少
positive / negative 是否构造错误
hard negative 是否太难
是否过拟合
训练参数是否不合理
```

## 14. 风险和注意事项

### 数据太少

当前评估集只有 30 条 case，直接微调容易过拟合。第一轮适合学习流程，不适合判断最终上限。

### 标签噪声

用规则从 `expectedDocuments`、`expectedHeadingPaths` 和 `expectedKeywords` 构造标签，可能误判相关性。后续最好引入人工抽检。

### Hard negative 质量

hard negative 太容易，模型学不到细粒度区分；太难或标错，会让训练不稳定。

### 评估泄漏

同一个 case 的样本不能同时进入 train 和 eval。

### 不要过早引入 LoRA

LoRA / QLoRA 是参数更新方式。第一轮先理解训练目标和数据构造，再学习参数高效微调会更稳。

## 15. 后续步骤

建议后续按以下顺序推进：

```text
1. 编写数据构造脚本（已完成）
2. 生成 reranker_train.jsonl / reranker_eval.jsonl（已完成）
3. 检查样本质量（已完成）
4. 编写最小训练脚本（已完成）
5. 跑极小步训练（已完成）
6. 加载微调模型
7. 跑 RAG 离线评估
8. 复盘指标变化
```

当前已新增：

```text
ai-service/fine_tuning/build_reranker_dataset.py
ai-service/fine_tuning/train_reranker_pairwise.py
ai-service/fine_tuning/train_reranker_trainer.py
ai-service/fine_tuning/train_reranker_lora.py
ai-service/fine_tuning/smoke_load_lora_reranker.py
ai-service/fine_tuning/data/reranker_train.jsonl
ai-service/fine_tuning/data/reranker_eval.jsonl
ai-service/fine_tuning/data/reranker_dataset_summary.json
docs/reranker-training-code-walkthrough.md
docs/reranker-trainer-code-walkthrough.md
docs/transformers-trainer-lifecycle.md
docs/peft-lora-learning.md
```

训练脚本逐函数学习笔记：

```text
docs/reranker-training-code-walkthrough.md
docs/reranker-trainer-code-walkthrough.md
docs/transformers-trainer-lifecycle.md
docs/peft-lora-learning.md
```

数据构造命令：

```powershell
cd ai-service
python fine_tuning\build_reranker_dataset.py
```

极小步训练烟测命令：

```powershell
cd ai-service
python fine_tuning\train_reranker_pairwise.py --max-train-steps 1 --batch-size 1 --output-dir fine_tuning\outputs\smoke-test-reranker
```

正式小规模训练可以先使用：

```powershell
cd ai-service
python fine_tuning\train_reranker_pairwise.py --epochs 1 --batch-size 1 --output-dir D:\models\workpilot-bge-reranker-v2-m3-ft
```

Trainer 版烟测命令：

```powershell
cd ai-service
python fine_tuning\train_reranker_trainer.py --max-train-steps 1 --batch-size 1 --skip-save-model --output-dir fine_tuning\outputs\smoke-test-trainer-reranker
```

Trainer 版正式小规模训练命令：

```powershell
cd ai-service
python fine_tuning\train_reranker_trainer.py --epochs 1 --batch-size 1 --output-dir D:\models\workpilot-bge-reranker-v2-m3-ft-trainer
```

LoRA 版烟测命令：

```powershell
cd ai-service
python fine_tuning\train_reranker_lora.py --max-train-steps 1 --batch-size 1 --skip-save-model --output-dir fine_tuning\outputs\smoke-test-lora-reranker
```

LoRA 版正式小规模训练命令：

```powershell
cd ai-service
python fine_tuning\train_reranker_lora.py --epochs 1 --batch-size 1 --output-dir D:\models\workpilot-bge-reranker-v2-m3-lora
```

LoRA 第一版默认配置：

```text
target_modules = query value
lora_r = 8
lora_alpha = 16
lora_dropout = 0.05
```

当前 `bge-reranker-v2-m3` 的线性层名称是 RoBERTa 风格，例如：

```text
roberta.encoder.layer.0.attention.self.query
roberta.encoder.layer.0.attention.self.value
roberta.encoder.layer.0.attention.output.dense
roberta.encoder.layer.0.intermediate.dense
roberta.encoder.layer.0.output.dense
```

因此第一轮 LoRA 选择 `query/value` 作为低成本起点。烟测结果：

```text
trainable params: 1,837,057
all params: 569,592,834
trainable%: 0.3225
eval_pairwiseAccuracy: 0.8667
eval_averageMargin: 3.5116
```

保存 adapter 的 1 step 烟测产物中，`adapter_model.safetensors` 约 7.36MB，明显小于全量模型权重。

LoRA adapter 加载验证命令：

```powershell
cd ai-service
python fine_tuning\smoke_load_lora_reranker.py --adapter-path fine_tuning\outputs\smoke-test-lora-reranker-save
```

LoRA adapter merge 验证命令：

```powershell
cd ai-service
python fine_tuning\smoke_load_lora_reranker.py --adapter-path fine_tuning\outputs\smoke-test-lora-reranker-save --merge-and-score --no-compare-base
```

说明：项目内的 `fine_tuning\outputs\smoke-test-reranker` 只是 1 step 烟测产物，主要用于验证模型加载、训练、保存和评估链路能跑通，不建议作为正式模型使用。
