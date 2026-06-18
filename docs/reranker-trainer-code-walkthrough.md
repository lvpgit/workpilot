# Transformers Trainer 版 Reranker 训练笔记

## 1. 文档目的

本文档用于对照 `ai-service/fine_tuning/train_reranker_trainer.py` 学习 Transformers `Trainer` 版 reranker 微调流程。

它和手写版 `train_reranker_pairwise.py` 使用同一类数据和同一个训练目标：

```text
query + positive + negative
训练目标：positive_score > negative_score
loss：-logsigmoid(positive_score - negative_score)
```

区别在于：

```text
手写版：自己写 epoch、batch、backward、optimizer.step、scheduler.step。
Trainer 版：把训练循环交给 Trainer，但保留自定义 Dataset、DataCollator 和 compute_loss。
```

## 2. Trainer 版多了哪些概念

Trainer 版核心组件是：

| 组件 | 作用 |
|---|---|
| `Dataset` | 提供单条样本 |
| `DataCollator` | 把样本列表拼成 batch，并做 tokenizer |
| `TrainingArguments` | 配置训练参数、评估策略、学习率、batch size |
| `Trainer` | 封装训练循环、反向传播、优化器、scheduler、日志、评估 |
| `compute_loss` | 自定义任务 loss |
| `prediction_step` | 自定义评估时返回什么预测值 |
| `compute_metrics` | 把预测值转换成评估指标 |

可以理解为：

```text
Trainer 不会替你定义任务目标。
Trainer 只是替你管理训练流程。
```

我们的任务目标仍然要通过 `compute_loss` 明确写出来。

## 3. PairwiseRerankerDataset

`PairwiseRerankerDataset` 包装 jsonl 读取后的 records。

它返回：

```python
{
    "query": "...",
    "positive": "...",
    "negative": "..."
}
```

这里还没有 tokenizer，也还没有 tensor。

Dataset 的职责只是：

```text
告诉 Trainer：第 i 条样本是什么。
```

## 4. PairwiseDataCollator

DataCollator 接收一个样本列表，例如：

```text
[
  {"query": "...", "positive": "...", "negative": "..."},
  {"query": "...", "positive": "...", "negative": "..."}
]
```

然后做两组 tokenizer：

```text
query + positive
query + negative
```

输出字段会加前缀：

```text
positive_input_ids
positive_attention_mask
negative_input_ids
negative_attention_mask
```

如果模型有 `token_type_ids`，也会有：

```text
positive_token_type_ids
negative_token_type_ids
```

DataCollator 的职责是：

```text
把原始样本文本变成一个 batch 的模型输入 tensor。
```

## 5. PairwiseRerankerTrainer

`PairwiseRerankerTrainer` 继承自 `Trainer`，主要覆盖两个方法：

```text
compute_loss
prediction_step
```

### 5.1 compute_loss

默认 Trainer 通常期望 batch 里有：

```text
input_ids
attention_mask
labels
```

然后模型自己返回：

```text
outputs.loss
```

但我们的 pairwise reranker batch 不是这种结构。它有：

```text
positive_input_ids
negative_input_ids
...
```

而且 loss 不是普通分类交叉熵，而是：

```text
-logsigmoid(positive_score - negative_score)
```

所以必须覆盖 `compute_loss`。

流程是：

```text
抽取 positive_* 输入
抽取 negative_* 输入
模型分别计算 positive_score / negative_score
计算 margins = positive_score - negative_score
计算 pairwise loss
```

这说明：

```text
Trainer 可以封装训练循环，但不能自动知道你的任务 loss。
```

### 5.2 prediction_step

Trainer 做评估时，需要知道：

```text
loss 是什么
predictions 是什么
labels 是什么
```

对 pairwise reranker 来说，我们把：

```text
predictions = positive_score - negative_score
labels = 全 1
```

这里的 labels 全 1 表示：

```text
每个 pair 的正确目标都是 positive 应该赢过 negative。
```

后续 `compute_metrics` 只需要判断：

```text
margin > 0
```

就能得到 pairwise accuracy。

## 6. TrainingArguments

`TrainingArguments` 管训练工程参数，例如：

```text
output_dir
batch_size
epochs
learning_rate
weight_decay
warmup_ratio
max_grad_norm
eval_strategy
save_strategy
```

在手写版里，这些逻辑分散在：

```text
for epoch
make_batches
AdamW
get_linear_schedule_with_warmup
clip_grad_norm_
evaluate
save_model
```

Trainer 版把这些训练流程统一交给 `TrainingArguments + Trainer` 管理。

当前脚本里：

```text
eval_strategy="epoch"
save_strategy="no"
remove_unused_columns=False
report_to=[]
```

其中 `remove_unused_columns=False` 很重要。

因为我们的 batch 字段不是标准的 `input_ids`、`labels`，如果让 Trainer 自动移除“未使用字段”，可能会把 `positive_*` / `negative_*` 这类自定义字段删掉。

## 7. Trainer 帮我们封装了什么

Trainer 主要帮我们封装：

```text
epoch 循环
batch 迭代
loss.backward()
optimizer.step()
scheduler.step()
gradient clipping
日志打印
评估循环
指标聚合
模型保存入口
```

但它没有封装：

```text
你的数据到底表示什么监督信号
你的 loss 应该怎么计算
你的 metrics 应该怎么解释
```

这些仍然要自己写。

## 8. 和手写版的对应关系

| 手写版 | Trainer 版 |
|---|---|
| `load_jsonl` | `load_jsonl` |
| `make_batches` | `Trainer` 内部 DataLoader |
| `encode_pairs` | `PairwiseDataCollator` |
| `compute_scores` | `PairwiseRerankerTrainer._compute_scores` |
| `pairwise_loss` | `PairwiseRerankerTrainer.compute_loss` |
| `optimizer.step` | `Trainer` 内部 |
| `scheduler.step` | `Trainer` 内部 |
| `evaluate` | `prediction_step + compute_metrics` |
| `save_model` | `trainer.save_model` |

这就是学习 Trainer 的关键：

```text
不是训练逻辑消失了。
而是训练逻辑被移动到了 Trainer 的生命周期里。
```

## 9. 烟测命令

为了避免烟测时保存 2GB 级别模型，可以使用：

```powershell
cd ai-service
python fine_tuning\train_reranker_trainer.py --max-train-steps 1 --batch-size 1 --skip-save-model --output-dir fine_tuning\outputs\smoke-test-trainer-reranker
```

当前烟测结果：

```json
{
  "eval_pairwiseAccuracy": 0.8666666666666667,
  "eval_averageMargin": 3.5115952491760254,
  "eval_records": 30.0
}
```

`--skip-save-model` 只适合烟测。正式训练时不要加这个参数。

## 10. 正式训练命令

可以输出到项目外模型目录：

```powershell
cd ai-service
python fine_tuning\train_reranker_trainer.py --epochs 1 --batch-size 1 --output-dir D:\models\workpilot-bge-reranker-v2-m3-ft-trainer
```

训练结束后，输出目录会包含：

```text
模型权重
模型配置
tokenizer 文件
trainer_run_config.json
eval_results.json
```

## 11. 学习重点

看 Trainer 版时，重点关注：

```text
Dataset 负责提供单条样本。
DataCollator 负责把样本变成 batch tensor。
compute_loss 负责定义训练目标。
Trainer 负责跑训练循环。
TrainingArguments 负责训练参数配置。
prediction_step + compute_metrics 负责评估解释。
```

如果能把这些关系讲清楚，就说明已经理解了 Trainer 封装的边界。
