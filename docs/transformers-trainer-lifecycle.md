# Transformers Trainer 生命周期与手写训练循环对比

## 1. 文档目的

本文档用于理解 Transformers `Trainer` 在训练和评估时大致做了什么，以及它和手写 PyTorch 训练循环之间的对应关系。

重点不是记住 `Trainer` 源码细节，而是搞清楚：

```text
trainer.train() 触发了哪些阶段
trainer.evaluate() 触发了哪些阶段
Dataset、DataCollator、compute_loss、prediction_step、compute_metrics 分别什么时候被调用
哪些逻辑被 Trainer 封装
哪些逻辑仍然必须由我们自己定义
```

当前对照对象：

```text
手写版：ai-service/fine_tuning/train_reranker_pairwise.py
Trainer 版：ai-service/fine_tuning/train_reranker_trainer.py
```

两个版本使用同一个 pairwise reranker 目标：

```text
positive_score > negative_score
loss = -logsigmoid(positive_score - negative_score)
```

## 2. 手写训练循环长什么样

手写版训练循环可以简化成：

```python
for epoch in range(epochs):
    model.train()
    batches = make_batches(train_records)

    for batch in batches:
        positive_inputs = encode_pairs(batch, "positive")
        negative_inputs = encode_pairs(batch, "negative")

        positive_scores = compute_scores(model, positive_inputs)
        negative_scores = compute_scores(model, negative_inputs)
        loss = pairwise_loss(positive_scores, negative_scores)

        optimizer.zero_grad()
        loss.backward()
        clip_grad_norm_(model.parameters(), max_norm=1.0)
        optimizer.step()
        scheduler.step()

    metrics = evaluate(model, eval_records)
```

这段代码里，每一步都在脚本中显式出现：

```text
怎么切 batch
怎么 tokenizer
怎么算 score
怎么算 loss
什么时候 backward
什么时候 optimizer.step
什么时候 scheduler.step
什么时候 evaluate
```

因此手写版适合学习底层训练流程。

## 3. Trainer 版训练入口

Trainer 版入口大致是：

```python
trainer = PairwiseRerankerTrainer(
    model=model,
    args=training_args,
    train_dataset=train_dataset,
    eval_dataset=eval_dataset,
    data_collator=data_collator,
    compute_metrics=compute_metrics,
)

trainer.train()
trainer.evaluate()
```

看起来代码少了很多，但训练逻辑没有消失，而是被移动到 `Trainer` 内部。

我们仍然必须提供：

```text
model：待训练模型
args：训练参数
train_dataset：训练样本
eval_dataset：评估样本
data_collator：如何把样本变成 batch tensor
compute_loss：如何计算训练 loss
prediction_step：评估时返回什么 prediction
compute_metrics：如何从 prediction 计算指标
```

## 4. trainer.train() 生命周期

`trainer.train()` 可以粗略理解为以下流程：

```text
1. 根据 train_dataset 创建 DataLoader
2. DataLoader 从 Dataset 取多条样本
3. DataCollator 把样本列表拼成 tensor batch
4. Trainer 进入训练循环
5. 调用 training_step
6. training_step 内部调用 compute_loss
7. compute_loss 返回 loss
8. Trainer 执行 loss.backward()
9. Trainer 执行梯度裁剪
10. Trainer 执行 optimizer.step()
11. Trainer 执行 scheduler.step()
12. Trainer 清理梯度并记录日志
13. 满足评估策略时调用 evaluate
14. 训练结束后返回训练结果
```

对应到当前 pairwise reranker：

```text
Dataset 返回 query / positive / negative
DataCollator 生成 positive_* / negative_* tensor
compute_loss 分别计算 positive_score / negative_score
Trainer 负责 backward、optimizer、scheduler 和日志
```

## 5. DataLoader、Dataset、DataCollator 的关系

这三个对象容易混淆，可以这样拆：

```text
Dataset：知道第 i 条样本是什么
DataLoader：负责按 batch_size 取一批样本
DataCollator：负责把这一批样本整理成模型输入
```

在当前 Trainer 版中：

```text
PairwiseRerankerDataset.__getitem__
-> 返回 query / positive / negative 字符串

Trainer 内部 DataLoader
-> 按 batch_size 取多条样本

PairwiseDataCollator.__call__
-> tokenizer(query, positive)
-> tokenizer(query, negative)
-> 返回 positive_input_ids / negative_input_ids 等 tensor
```

所以 tokenizer 不在 Dataset 中做，而是在 DataCollator 中做。

这样做的好处是：

```text
DataCollator 可以按当前 batch 动态 padding
避免所有样本都 padding 到全局最长长度
更节省显存和计算
```

## 6. training_step 和 compute_loss

Trainer 内部的训练单步通常会走到 `training_step`。

可以简化理解为：

```python
def training_step(model, inputs):
    model.train()
    loss = self.compute_loss(model, inputs)
    loss.backward()
    return loss
```

实际源码会复杂很多，例如处理混合精度、分布式训练、梯度累积等，但核心关系是：

```text
training_step 负责训练一个 batch
compute_loss 负责告诉 Trainer 这个 batch 的 loss 怎么算
```

默认 `Trainer.compute_loss()` 通常假设：

```text
batch 里有 labels
model(**inputs) 能返回 outputs.loss
```

但我们的 pairwise batch 是：

```text
positive_input_ids
positive_attention_mask
negative_input_ids
negative_attention_mask
```

模型本身不知道如何计算：

```text
-logsigmoid(positive_score - negative_score)
```

所以我们必须重写：

```python
@override
def compute_loss(...):
    ...
```

这就是 Trainer 版最关键的自定义点。

## 7. optimizer 和 scheduler 在哪里

手写版里有：

```python
optimizer = AdamW(...)
scheduler = get_linear_schedule_with_warmup(...)

optimizer.step()
scheduler.step()
```

Trainer 版里，我们没有直接写这些。

它们由：

```text
TrainingArguments
Trainer
```

共同管理。

例如：

```text
learning_rate
weight_decay
warmup_ratio
max_grad_norm
num_train_epochs
max_steps
```

这些参数会影响 Trainer 创建 optimizer、scheduler 以及执行训练步。

所以不是没有 optimizer 和 scheduler，而是：

```text
它们从显式代码变成了 Trainer 的内部流程。
```

## 8. trainer.evaluate() 生命周期

`trainer.evaluate()` 可以粗略理解为：

```text
1. 根据 eval_dataset 创建 DataLoader
2. DataLoader 从 Dataset 取评估样本
3. DataCollator 把样本列表拼成 tensor batch
4. Trainer 进入 evaluation_loop
5. 每个 batch 调用 prediction_step
6. prediction_step 返回 loss、predictions、labels
7. Trainer 汇总所有 batch 的 predictions 和 labels
8. 调用 compute_metrics
9. 返回 eval_loss 和自定义指标
```

对当前 reranker 来说：

```text
prediction_step 返回 margin = positive_score - negative_score
compute_metrics 判断 margin > 0 的比例
```

因此：

```text
eval_pairwiseAccuracy = margin > 0 的样本比例
```

## 9. 为什么要重写 prediction_step

默认 `Trainer.prediction_step()` 通常假设：

```text
模型输出 logits
batch 中有 labels
评估时返回 loss、logits、labels
```

但我们的任务不是普通分类。

我们真正想评估的是：

```text
positive_score 是否大于 negative_score
```

所以需要把：

```text
margin = positive_score - negative_score
```

作为 prediction 返回给 `compute_metrics`。

当前实现中：

```text
predictions = margins
labels = 全 1
```

`labels` 在这里不是传统分类标签，而是为了满足 Trainer 评估接口需要。真正的判断逻辑在 `compute_metrics` 中：

```text
margin > 0 表示排序正确
```

## 10. compute_metrics 做什么

`compute_metrics` 接收 Trainer 汇总后的预测结果。

当前逻辑是：

```python
margins = eval_prediction.predictions
pairwiseAccuracy = mean(margins > 0)
averageMargin = mean(margins)
records = len(margins)
```

它不参与训练，不会影响梯度更新。

它只负责：

```text
把模型输出解释成人能读懂的评估指标。
```

## 11. 手写版和 Trainer 版完整对照

| 训练阶段 | 手写版 | Trainer 版 |
|---|---|---|
| 读取 jsonl | `load_jsonl` | `load_jsonl` |
| 单条样本访问 | list / batch 切片 | `PairwiseRerankerDataset.__getitem__` |
| batch 构造 | `make_batches` | Trainer 内部 `DataLoader` |
| tokenizer | `encode_pairs` | `PairwiseDataCollator` |
| 模型前向 | `compute_scores` | `_compute_scores` |
| loss 计算 | `pairwise_loss` | `compute_loss` |
| 清空梯度 | `optimizer.zero_grad()` | Trainer 内部 |
| 反向传播 | `loss.backward()` | Trainer 内部 |
| 梯度裁剪 | `clip_grad_norm_` | Trainer 内部，受 `max_grad_norm` 控制 |
| 参数更新 | `optimizer.step()` | Trainer 内部 |
| 学习率更新 | `scheduler.step()` | Trainer 内部 |
| 训练日志 | `print(...)` | Trainer 内部 logging |
| 评估循环 | `evaluate` | `trainer.evaluate()` |
| 单步评估输出 | 手写计算 margin | `prediction_step` |
| 指标计算 | `evaluate` 内部计算 | `compute_metrics` |
| 模型保存 | `save_model` | `trainer.save_model` |

## 12. 哪些逻辑被封装了

Trainer 封装了这些工程性训练流程：

```text
DataLoader 创建
epoch / step 循环
梯度累积
反向传播
梯度裁剪
optimizer 创建和更新
scheduler 创建和更新
日志记录
定期评估
checkpoint 保存
分布式训练适配
混合精度训练适配
```

这也是 Trainer 的价值：

```text
减少重复训练工程代码。
```

## 13. 哪些逻辑仍然必须自己写

Trainer 不会自动理解业务任务。

下面这些仍然要自己定义：

```text
数据如何表达监督信号
Dataset 返回什么字段
DataCollator 如何组 batch
模型输出如何解释
loss 如何计算
评估指标如何计算
模型保存后如何接入业务链路
```

对当前 pairwise reranker 来说，最关键的是：

```text
compute_loss 定义训练目标。
prediction_step 定义评估输出。
compute_metrics 定义指标解释。
```

## 14. 学习时怎么读 Trainer 代码

建议按这条线阅读：

```text
run_training
-> PairwiseRerankerDataset
-> PairwiseDataCollator
-> build_training_arguments
-> PairwiseRerankerTrainer.compute_loss
-> PairwiseRerankerTrainer.prediction_step
-> compute_metrics
```

不要一开始就陷入 Trainer 源码。先理解这些扩展点：

```text
Dataset：数据从哪里来
DataCollator：batch 怎么变成 tensor
compute_loss：训练目标是什么
prediction_step：评估时拿什么当预测值
compute_metrics：怎么解释预测值
```

这几个点明白后，再看 Trainer 源码会更轻松。

## 15. 一句话总结

手写版让你看见完整训练流程。

Trainer 版让你把通用训练流程交给框架，只保留任务相关的自定义逻辑。

对 pairwise reranker 来说，任务相关逻辑就是：

```text
query-positive / query-negative 如何编码
positive_score / negative_score 如何计算
pairwise loss 如何定义
margin 如何转成评估指标
```
