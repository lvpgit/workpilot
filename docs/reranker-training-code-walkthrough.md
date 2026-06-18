# Reranker 训练脚本逐函数学习笔记

## 1. 文档目的

本文档用于对照 `ai-service/fine_tuning/train_reranker_pairwise.py` 学习一次最小 reranker 微调流程。

重点不是背 API，而是理解这些代码分别对应微调流程中的哪一步：

```text
读取数据
-> tokenizer 编码
-> 模型前向传播
-> 从 logits 抽取相关性分数
-> 计算 pairwise ranking loss
-> 反向传播计算梯度
-> optimizer 更新参数
-> scheduler 调整学习率
-> eval 验证排序效果
-> 保存模型
```

当前脚本使用的是：

```text
Transformers + PyTorch 手写训练循环
```

它不是封装最少代码的方式，但很适合学习微调底层流程。

## 2. 数据长什么样

训练数据来自：

```text
ai-service/fine_tuning/data/reranker_train.jsonl
ai-service/fine_tuning/data/reranker_eval.jsonl
```

每一行是一个 pairwise 样本：

```json
{
  "query": "员工连续输错五次密码后，账号会锁定多久？",
  "positive": "普通密码错误导致的账号锁定会在三十分钟后自动解除。",
  "negative": "员工离职时，账号会在离职生效日自动停用。"
}
```

它表达的训练信号是：

```text
对于同一个 query，positive 应该比 negative 得分更高。
```

所以这个任务不是分类模型常见的：

```text
这个样本标签是 0 还是 1？
```

而是排序任务：

```text
这两个候选片段谁更应该排在前面？
```

## 3. 配置对象：TrainConfig

`TrainConfig` 保存训练脚本需要的参数：

```text
model_path：基础模型路径
train_path：训练数据路径
eval_path：评估数据路径
output_dir：模型输出目录
max_length：tokenizer 截断长度
batch_size：每个 batch 的样本数
epochs：训练轮数
learning_rate：学习率
weight_decay：权重衰减
warmup_ratio：学习率 warmup 比例
random_seed：随机种子
max_train_steps：烟测时限制最大训练步数
device：训练设备
```

它的作用是把命令行参数集中成一个对象，避免训练函数里到处传散落的参数。

## 4. parse_args：解析命令行参数

`parse_args()` 使用 `argparse` 读取命令行参数。

例如：

```powershell
python fine_tuning\train_reranker_pairwise.py --epochs 1 --batch-size 1
```

这类参数会被转成 `TrainConfig`。

这个函数里还有一些边界校验：

```text
max_length 必须大于 0
batch_size 必须大于 0
learning_rate 必须大于 0
warmup_ratio 必须在 [0, 1) 之间
```

这些校验不是模型原理的一部分，但属于训练工程里的基本防护。否则参数写错时，错误可能拖到训练中途才暴露。

## 5. load_jsonl 和 validate_record：读取并校验数据

`load_jsonl(path)` 按行读取 jsonl 文件。

流程是：

```text
打开文件
-> 一行一行读取
-> json.loads 转成 dict
-> validate_record 校验字段
-> 加入 records
```

`validate_record()` 要求每条样本至少包含：

```text
query
positive
negative
```

这三个字段缺一个都不能训练，因为 pairwise reranker 的一次训练样本必须包含：

```text
一个问题
一个正样本片段
一个负样本片段
```

这里还没有把文本变成 tensor，只是把 jsonl 数据读成 Python 字典。

## 6. set_random_seed：设置随机种子

`set_random_seed(seed)` 设置：

```text
Python random seed
PyTorch CPU seed
PyTorch CUDA seed
```

这样做是为了降低实验随机性。

训练里有一些随机行为：

```text
训练样本 shuffle
模型内部可能存在随机操作
GPU 计算可能存在随机性
```

设置随机种子不能保证所有环境 100% 完全一致，但可以让实验更可复现。

## 7. resolve_device：选择 CPU 或 GPU

`resolve_device(device)` 用来选择训练设备。

逻辑是：

```text
如果用户显式传了 --device，就使用用户指定设备
否则如果 torch.cuda.is_available() 为 true，就使用 cuda
否则使用 cpu
```

返回值是 `torch.device`。

之后这句：

```python
model.to(device)
```

会把模型参数移动到对应设备。

tokenizer 输出的 tensor 也需要移动到同一个设备，否则会出现：

```text
model 在 GPU，input tensor 在 CPU
```

这类设备不一致错误。

## 8. load_model_and_tokenizer：加载 tokenizer 和模型

当前代码：

```python
tokenizer = AutoTokenizer.from_pretrained(
    str(model_path),
    trust_remote_code=True,
)
model = AutoModelForSequenceClassification.from_pretrained(
    str(model_path),
    trust_remote_code=True,
)
```

### 8.1 为什么是 AutoTokenizer

`AutoTokenizer` 会根据模型目录里的 tokenizer 配置自动选择正确的 tokenizer 类型。

模型目录里通常包含：

```text
tokenizer.json
tokenizer_config.json
special_tokens_map.json
sentencepiece / bpe 相关文件
```

它负责把文本转成模型能吃的输入：

```text
input_ids
attention_mask
token_type_ids（部分模型有）
```

### 8.2 为什么是 AutoModelForSequenceClassification

Reranker 的输入是：

```text
query + passage
```

输出是：

```text
这个 passage 对 query 的相关性分数
```

这很接近“句对分类 / 句对打分”任务，所以使用：

```python
AutoModelForSequenceClassification
```

它加载的是：

```text
Transformer 主体 + sequence classification head
```

如果使用 `AutoModel`，通常只能拿到 hidden states，还需要自己写任务头把 hidden states 映射成相关性分数。

### 8.3 trust_remote_code 是什么

`trust_remote_code=True` 表示允许加载模型仓库里自定义的 Python 模型代码。

有些模型不是纯标准结构，需要自定义 class 才能正确加载。

本地学习阶段可以使用，但生产环境要谨慎：

```text
只信任明确来源的模型代码。
```

## 9. make_batches：构造 batch

`make_batches()` 做两件事：

```text
可选 shuffle
按 batch_size 切分样本
```

训练时：

```python
shuffle=True
```

评估时：

```python
shuffle=False
```

训练打乱样本是为了减少模型对数据顺序的依赖。

评估不打乱，方便结果稳定和排查。

## 10. encode_pairs：把文本变成模型输入

当前代码的核心是：

```python
encoded = tokenizer(
    queries,
    passages,
    padding=True,
    truncation=True,
    max_length=max_length,
    return_tensors="pt",
)
```

这里的 `queries` 是一个 batch 的问题列表。

`passages` 是对应的 positive 或 negative 片段列表。

Tokenizer 会把句对编码成类似：

```text
[CLS] query [SEP] passage [SEP]
```

实际特殊符号取决于具体模型。

返回结果通常包含：

```text
input_ids：token id
attention_mask：哪些 token 是有效内容
token_type_ids：句子 A / B 区分，部分模型才有
```

`return_tensors="pt"` 表示返回 PyTorch tensor。

最后：

```python
tensor.to(device)
```

把输入 tensor 移动到 CPU 或 GPU。

## 11. compute_scores：从模型输出中取相关性分数

当前代码：

```python
outputs = model(**encoded_inputs)
logits = outputs.logits
```

`model(**encoded_inputs)` 会执行前向传播。

`outputs` 是 Transformers 的模型输出对象，不只是一个 tensor。

对于 `AutoModelForSequenceClassification`，最重要的是：

```text
outputs.logits
```

在 reranker 场景里，logits 可以理解为：

```text
query-passage 相关性原始分数
```

当前脚本做了兼容处理：

```python
if logits.ndim == 2 and logits.shape[-1] == 1:
    return logits.squeeze(-1)
if logits.ndim == 2 and logits.shape[-1] > 1:
    return logits[:, -1]
return logits.reshape(-1)
```

含义是：

```text
[batch_size, 1]：压成 [batch_size]
[batch_size, 2] 或更多：取最后一列作为正类/相关类分数
其他形状：拉平成一维
```

最终返回：

```text
positive_scores 或 negative_scores
```

形状一般是：

```text
[batch_size]
```

## 12. pairwise_loss：排序损失

当前代码：

```python
return -functional.logsigmoid(positive_scores - negative_scores).mean()
```

数学形式：

```text
loss = -log(sigmoid(pos_score - neg_score))
```

它的目标是：

```text
pos_score > neg_score
```

当模型已经让：

```text
pos_score - neg_score 很大
```

那么：

```text
sigmoid(diff) 接近 1
-log(sigmoid(diff)) 接近 0
loss 很小
```

当模型错误地让：

```text
pos_score <= neg_score
```

那么：

```text
sigmoid(diff) 小于或接近 0.5
-log(sigmoid(diff)) 变大
loss 变大
```

这会在反向传播时推动模型：

```text
提高 positive 的分数
降低 negative 的分数
```

注意：这里不是先把 logits 变成概率再做分类，而是直接使用 logits 作为排序分数。

## 13. build_optimizer_and_scheduler：创建优化器和学习率调度器

当前代码使用：

```python
AdamW
get_linear_schedule_with_warmup
```

### 13.1 AdamW

优化器负责用梯度更新参数。

基础形式可以理解为：

```text
参数 = 参数 - learning_rate * gradient
```

AdamW 会结合：

```text
当前梯度
历史梯度一阶动量
历史梯度二阶动量
weight decay
```

所以它比普通 SGD 更适合常见 Transformer 微调。

### 13.2 scheduler

Scheduler 负责调整学习率。

当前是 linear warmup + linear decay：

```text
前期：学习率从 0 慢慢升高
后期：学习率逐步下降
```

`warmup_steps` 来自：

```python
math.floor(total_steps * config.warmup_ratio)
```

如果总步数是 100，`warmup_ratio=0.1`，那么前 10 步是 warmup。

## 14. train：完整训练主循环

`train(config)` 是整个脚本的核心。

### 14.1 初始化阶段

```python
set_random_seed(config.random_seed)
train_records = load_jsonl(config.train_path)
eval_records = load_jsonl(config.eval_path)
tokenizer, model = load_model_and_tokenizer(config.model_path)
device = resolve_device(config.device)
model.to(device)
```

这段完成：

```text
设置随机种子
读取训练和评估数据
加载 tokenizer 和模型
选择 CPU / GPU
把模型移动到目标设备
```

### 14.2 计算总训练步数

```python
steps_per_epoch = math.ceil(len(train_records) / config.batch_size)
total_steps = steps_per_epoch * config.epochs
```

`total_steps` 用于创建 scheduler。

如果传了：

```text
--max-train-steps
```

会限制最大训练步数，方便做烟测。

### 14.3 进入 epoch

```python
for epoch in range(1, config.epochs + 1):
    model.train()
```

`model.train()` 会让模型进入训练模式。

它会影响 dropout、batch norm 等模块的行为。Transformer 微调中常见影响是 dropout。

### 14.4 一个 batch 的训练流程

每个 batch 内执行：

```python
positive_inputs = encode_pairs(...)
negative_inputs = encode_pairs(...)
positive_scores = compute_scores(model, positive_inputs)
negative_scores = compute_scores(model, negative_inputs)
loss = pairwise_loss(positive_scores, negative_scores)
```

这对应：

```text
编码正样本句对
编码负样本句对
模型给正样本打分
模型给负样本打分
计算排序损失
```

然后执行参数更新：

```python
optimizer.zero_grad()
loss.backward()
torch.nn.utils.clip_grad_norm_(model.parameters(), max_norm=1.0)
optimizer.step()
scheduler.step()
```

逐行解释：

| 代码 | 含义 |
|---|---|
| `optimizer.zero_grad()` | 清空上一轮累积的梯度 |
| `loss.backward()` | 根据 loss 反向传播，计算每个可训练参数的梯度 |
| `clip_grad_norm_` | 梯度裁剪，避免梯度过大导致训练不稳定 |
| `optimizer.step()` | 优化器根据梯度更新模型参数 |
| `scheduler.step()` | 调整下一步学习率 |

为什么先 `zero_grad()`？

PyTorch 默认会累积梯度。如果不清空，当前 batch 的梯度会和上一个 batch 的梯度叠加。

### 14.5 每轮训练后评估

每个 epoch 结束后：

```python
eval_metrics = evaluate(...)
```

这样可以看到当前模型是否真的学会了：

```text
positive_score > negative_score
```

注意：这里的 eval 只是 reranker pairwise 评估，不等于完整 RAG 评估。

## 15. evaluate：验证 positive 是否排在 negative 前面

`evaluate()` 使用：

```python
model.eval()
with torch.no_grad():
```

`model.eval()` 表示进入评估模式。

`torch.no_grad()` 表示不构建梯度计算图。

评估时不需要更新参数，所以这样可以：

```text
节省显存
加快推理
避免误更新
```

核心逻辑是：

```python
margins_tensor = positive_scores - negative_scores
correct += int((margins_tensor > 0).sum().detach().cpu())
```

也就是：

```text
如果 positive_score > negative_score，说明这个 pair 排序正确。
```

返回指标：

```text
pairwiseAccuracy：正样本排在负样本前面的比例
averageMargin：positive_score - negative_score 的平均值
records：评估样本数量
```

`averageMargin` 越大，说明模型把正负样本分得越开。但它不是唯一指标，也不能直接等同于完整 RAG 效果。

## 16. save_model：保存模型和 tokenizer

当前代码：

```python
model.save_pretrained(str(output_dir))
tokenizer.save_pretrained(str(output_dir))
```

它会保存：

```text
模型权重
模型配置
tokenizer 文件
特殊 token 配置
```

之后可以再用：

```python
AutoTokenizer.from_pretrained(output_dir)
AutoModelForSequenceClassification.from_pretrained(output_dir)
```

重新加载微调后的模型。

脚本还额外保存：

```text
train_config.json
```

用于记录这次训练使用的参数。

这是很重要的实验习惯，因为只保存模型但不保存训练配置，后续很难复现实验。

## 17. write_metrics：保存评估指标

`write_metrics()` 把最终评估指标写到：

```text
eval_metrics.json
```

示例：

```json
{
  "pairwiseAccuracy": 0.8667,
  "averageMargin": 4.01,
  "records": 30
}
```

这表示：

```text
在 pairwise eval 数据上，有 86.67% 的样本满足 positive_score > negative_score。
```

它只能说明 reranker 单独排序能力，不能完全代表 RAG 问答效果。

完整 RAG 效果还要跑：

```powershell
cd ai-service
python -m evaluation.evaluate_rag
```

## 18. main：脚本入口

入口代码：

```python
if __name__ == "__main__":
    main()
```

表示只有直接运行这个文件时，才会执行：

```python
train(parse_args())
```

如果这个文件被其他模块 import，则不会自动启动训练。

## 19. 当前脚本的整体数据流

可以把当前脚本理解成：

```text
jsonl 样本
-> Python dict
-> query / positive / negative 文本
-> tokenizer 编码成 input_ids / attention_mask
-> model 前向传播
-> outputs.logits
-> positive_scores / negative_scores
-> pairwise loss
-> loss.backward() 计算梯度
-> optimizer.step() 更新模型参数
-> eval 计算 pairwiseAccuracy
-> save_pretrained 保存 checkpoint
```

## 20. 这份代码适合学习什么

这份脚本适合学习：

```text
Transformers 如何加载模型和 tokenizer
文本如何变成 tensor
模型输出 logits 如何变成任务分数
pairwise loss 如何训练排序模型
loss.backward 和 optimizer.step 的分工
scheduler 在训练里扮演什么角色
eval 和 train 模式有什么区别
save_pretrained 保存了什么
```

它暂时没有覆盖：

```text
Transformers Trainer
FlagEmbedding 官方训练封装
LoRA / QLoRA
分布式训练
混合精度训练
更完整的 reranker 指标，如 MRR / nDCG
```

这些可以作为后续学习阶段继续补充。
