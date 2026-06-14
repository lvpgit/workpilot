# 模型微调学习笔记

## 1. 文档目的

本文档用于记录模型微调的通用概念、常见技术和不同模型微调时的主要差异。后续学习到新的训练方法、数据构造方式、评估指标或工程实践时，可以继续追加。

微调不是一个单独技术名，而是一类方法的统称。它通常表示：在已有预训练模型的基础上，用某个任务的数据继续训练，让模型在这个任务或领域上表现得更符合预期。

## 2. 微调到底在做什么

微调的核心不是简单“把知识塞进模型”，而是让模型学会某种稳定的输入输出关系。

常见目标包括：

| 目标 | 示例 |
|---|---|
| 学会分类 | 判断问题应该走知识库、工具、联网搜索还是直接回答 |
| 学会排序 | 判断某个知识片段是否能回答用户问题 |
| 学会格式 | 按固定 JSON、Markdown 或业务模板输出 |
| 学会风格 | 用企业客服、技术支持或审计口吻回答 |
| 学会任务步骤 | 按业务流程生成下一步操作建议 |
| 学会偏好 | 在多个可行回答中选择更符合人类偏好的回答 |

在企业 RAG 场景里，微调通常不应该用来替代知识库。大量变化的企业文档更适合放在 RAG 中检索，微调更适合处理稳定任务，例如路由分类、重排序、回答格式和领域表达习惯。

## 3. 先区分几个层级

学习微调时，最容易混淆的是“任务”“训练范式”和“参数更新方式”。

```text
任务层：分类、排序、生成、问答、摘要、工具选择
训练范式：SFT、对比学习、排序学习、DPO、RLHF
参数更新方式：全量微调、冻结部分层、LoRA、QLoRA、Adapter
工程工具：PyTorch、Transformers、PEFT、TRL、SentenceTransformers、FlagEmbedding
```

例如：

```text
微调一个分类模型，可以用全量微调，也可以用 LoRA。
微调一个 LLM 做客服回答，可以用 SFT，也可以用 LoRA/QLoRA 来降低训练成本。
微调一个 reranker，训练目标通常是 query-passage 相关性排序，不一定叫 LoRA。
```

所以一个完整微调方案通常要同时回答：

```text
要训练什么任务？
用什么基础模型？
训练数据长什么样？
用什么 loss？
更新哪些参数？
怎么评估？
怎么上线和回滚？
```

### 3.1 实现层级

微调工程通常可以分成四层：

| 层级 | 作用 | 例子 |
|---|---|---|
| 训练目标 | 决定模型要学什么 | 分类、排序、生成、偏好 |
| 参数更新方式 | 决定训练哪些参数 | 全量、冻结层、LoRA、QLoRA |
| 底层框架 | 负责张量计算和反向传播 | PyTorch、TensorFlow、JAX |
| 工程封装 | 简化训练流程 | Transformers、PEFT、TRL、FlagEmbedding |

现在开源微调生态里，最常见的底层框架是 PyTorch。很多工具看起来不是直接写 PyTorch，但底层仍然在做类似流程：

```python
for batch in dataloader:
    outputs = model(**batch)
    loss = outputs.loss
    loss.backward()
    optimizer.step()
    optimizer.zero_grad()
```

实际项目里通常不会从零手写训练循环，而是使用更高层封装：

| 工具 | 常见用途 |
|---|---|
| Transformers | 加载模型、tokenizer、Trainer |
| PEFT | LoRA、QLoRA、Adapter 等参数高效微调 |
| TRL | SFTTrainer、DPOTrainer、PPOTrainer |
| SentenceTransformers | Embedding / reranker 训练 |
| FlagEmbedding | BGE embedding / reranker 训练 |
| LLaMA-Factory | LLM SFT、LoRA、QLoRA 的工具化训练 |

### 3.2 通用训练流程

不同任务细节不同，但流程基本类似：

```text
1. 定义任务
2. 选择基础模型
3. 准备数据
4. 划分 train / validation / test
5. 选择训练范式和 loss
6. 选择参数更新方式
7. 训练
8. 验证集调参
9. 测试集评估
10. 保存模型或 adapter
11. 部署推理
12. 监控和回滚
```

SFT 更像一种有监督训练范式。它不规定必须更新全部参数，也不规定必须用 LoRA。你可以：

```text
SFT + 全量微调
SFT + 冻结 encoder 只训练分类头
SFT + LoRA
SFT + QLoRA
```

## 4. 常见微调对象

### 4.1 分类模型

分类模型的任务是：

```text
输入文本 -> 输出类别
```

例子：

```text
输入：最近有什么 AI 新闻？
输出：web_search

输入：临时权限最长能申请几天？
输出：rag
```

常见数据格式：

```json
{
  "text": "今天上海天气怎么样？",
  "label": "tool"
}
```

常见训练目标：

```text
cross entropy
```

常见评估指标：

```text
accuracy
precision
recall
F1
confusion matrix
```

特点：

- 数据结构最简单。
- 评估最直接。
- 很适合作为微调入门任务。
- 输出类别固定，泛化边界相对清晰。

### 4.2 排序模型 / Reranker

排序模型的任务是：

```text
query + passage -> relevance score
```

它通常用于 RAG 的检索后处理：

```text
先召回 TopK 候选片段
再用 reranker 重新排序
最后取 TopN 给回答模型
```

常见数据格式：

```json
{
  "query": "临时权限最长可以申请多少天？",
  "positive": "临时权限应设置明确的失效时间，原则上不超过三十天。",
  "negative": "员工离职时，账号会在离职生效日自动停用。"
}
```

也可以是：

```json
{
  "query": "临时权限最长可以申请多少天？",
  "passage": "临时权限应设置明确的失效时间，原则上不超过三十天。",
  "label": 1
}
```

常见训练方式：

| 方式 | 含义 |
|---|---|
| Pointwise | 单独判断一个 query-passage 是否相关 |
| Pairwise | 对同一 query，让 positive 分数高于 negative |
| Listwise | 对同一 query 的候选列表整体优化排序 |

常见评估指标：

```text
MRR
nDCG
Recall@K
Hit@K
Precision@K
```

特点：

- 非常适合 RAG 项目。
- 数据可以从检索日志、人工标注和评估集构造。
- Hard negative 很重要，也就是“看起来相关但不能回答问题”的负样本。
- 训练效果可以直接通过 RAG 离线评估观察。

### 4.3 Embedding 模型

Embedding 模型的任务是：

```text
文本 -> 向量
```

它希望语义相关的文本向量更接近，不相关的文本向量更远。

常见数据：

```json
{
  "query": "账号锁定多久恢复？",
  "positive": "普通密码错误导致的账号锁定会在三十分钟后自动解除。",
  "negative": "电子普通发票通常会发送到申请邮箱。"
}
```

常见训练目标：

```text
contrastive learning
triplet loss
multiple negatives ranking loss
```

特点：

- 影响召回层，不只是最终排序。
- 数据质量要求高。
- 训练和评估成本通常高于分类模型。
- 一旦效果不好，可能直接影响大量检索结果。

### 4.4 通用 LLM

通用 LLM 的任务是：

```text
指令 / 对话上下文 -> 生成回答
```

常见数据格式是对话：

```json
{
  "messages": [
    {"role": "system", "content": "你是企业内部知识助手。"},
    {"role": "user", "content": "根据知识片段回答：临时权限最长多久？"},
    {"role": "assistant", "content": "根据文档，临时权限原则上不超过三十天。"}
  ]
}
```

常见微调目标：

- 固定输出格式。
- 学会领域术语。
- 学会业务回答风格。
- 减少无关扩写。
- 更稳定地遵循工具调用或引用规范。

常见评估指标：

```text
格式正确率
任务成功率
事实一致性
引用准确率
人工偏好评分
```

特点：

- 数据构造和评估最难。
- 很容易学到“风格”，但不一定提升事实正确性。
- 在 RAG 场景中，优先级通常低于检索、重排和 prompt 约束。

## 5. 常见微调概念怎么分类

微调相关概念最好先按层级拆开，否则容易把 SFT、LoRA、PyTorch、RLHF 当成同一种东西。

| 类别 | 解决的问题 | 例子 |
|---|---|---|
| 训练思想 / 范式 | 模型要通过什么信号学习 | SFT、排序学习、对比学习、DPO、RLHF |
| 参数更新方式 | 训练时更新哪些参数 | 全量微调、冻结部分层、LoRA、QLoRA |
| 工程实现工具 | 用什么库把训练跑起来 | PyTorch、Transformers、PEFT、TRL、FlagEmbedding |
| 大概念 | 描述学习方式或迁移方式 | 迁移学习、强化学习、人工反馈学习 |

### 5.1 训练思想 / 范式

训练思想决定“模型从什么样的数据和反馈里学习”。

#### 5.1.1 SFT

SFT 是 Supervised Fine-Tuning，有监督微调。

它强调的是：

```text
输入 -> 标准答案
```

SFT 可以用于分类模型、排序模型和通用 LLM，只是数据格式和 loss 不同。

LLM SFT 示例：

```json
{
  "instruction": "根据知识片段回答问题。",
  "input": "知识片段：临时权限原则上不超过三十天。\n问题：临时权限最长多久？",
  "output": "临时权限原则上不超过三十天。"
}
```

分类 SFT 示例：

```json
{
  "text": "最近有什么 AI 新闻？",
  "label": "web_search"
}
```

排序 SFT 示例：

```json
{
  "query": "临时权限最长多久？",
  "passage": "临时权限原则上不超过三十天。",
  "label": 1
}
```

#### 5.1.2 排序学习

排序学习常用于 reranker。它关注的是同一个 query 下，哪些候选更应该排在前面。

常见方式：

| 方式 | 含义 |
|---|---|
| Pointwise | 单独判断一个 query-passage 是否相关 |
| Pairwise | 让 positive 分数高于 negative |
| Listwise | 对候选列表整体优化排序 |

#### 5.1.3 对比学习

对比学习常用于 embedding 模型。它希望：

```text
相关文本向量更近
不相关文本向量更远
```

常见训练目标包括 contrastive loss、triplet loss、multiple negatives ranking loss。

#### 5.1.4 DPO / 偏好优化

DPO 是 Direct Preference Optimization，常用于 LLM 对齐和偏好学习。

数据通常长这样：

```json
{
  "prompt": "请回答用户问题...",
  "chosen": "更好的回答",
  "rejected": "较差的回答"
}
```

它学习的是：

```text
同一个输入下，更偏好 chosen，而不是 rejected
```

DPO 使用偏好数据，但通常不显式训练 reward model，也不一定使用强化学习流程。

#### 5.1.5 强化学习与 RLHF

强化学习 Reinforcement Learning 是一类训练范式。它不是直接给标准答案，而是通过奖励信号学习行为：

```text
状态 state
-> 动作 action
-> 环境反馈 reward
-> 学习让长期 reward 更高
```

RLHF 是 Reinforcement Learning from Human Feedback，基于人类反馈的强化学习。它是强化学习在大模型对齐中的一种经典路线。

典型 RLHF 流程：

```text
1. 先做 SFT，让模型具备基本回答能力
2. 收集人类偏好数据，例如回答 A 优于回答 B
3. 训练 reward model，预测人类偏好
4. 用 PPO 等强化学习算法优化 LLM，使输出获得更高 reward
```

关系：

```text
强化学习 RL 是大类
RLHF 是使用人类反馈构造 reward 的一种 RL 方法
人工反馈学习比 RLHF 更宽，也可以包括 SFT、DPO、人工评估和数据筛选
```

### 5.2 参数更新方式

参数更新方式决定“训练时到底改模型的哪些参数”。它可以和不同训练范式组合使用。

```text
SFT + 全量微调
SFT + LoRA
DPO + LoRA
Reranker 排序学习 + 全量微调
Embedding 对比学习 + 冻结部分层
```

#### 5.2.1 全量微调

全量微调会更新模型的大部分或全部参数。

优点：

- 表达能力强。
- 对任务适配充分。

缺点：

- 显存和算力成本高。
- 训练产物大。
- 更容易破坏原模型能力。
- 对数据量和训练稳定性要求更高。

适用场景：

- 模型较小。
- 数据量较大。
- 任务和原模型差异较大。
- 有足够训练资源和评估能力。

#### 5.2.2 冻结部分层

冻结部分层表示保留大部分预训练参数不变，只训练少量层或一个新任务头。

常见例子：

```text
冻结 encoder，只训练分类头
冻结底层，只训练高层
```

它适合数据量较小、任务较简单或只想快速验证效果的场景。

#### 5.2.3 LoRA

LoRA 是 Low-Rank Adaptation，低秩适配。

它的核心思想是：

```text
冻结原模型大部分参数
在部分线性层旁边加少量可训练参数
只训练这些新增参数
```

可以把 LoRA 理解成给模型装一个“小适配器”。

优点：

- 显存占用低。
- 训练速度快。
- 产物小。
- 可以为不同任务保存不同 adapter。

缺点：

- 表达能力通常弱于全量微调。
- LoRA 插入位置、rank、学习率等超参数会影响效果。
- 对特别复杂或差异很大的任务可能不够。

LoRA 主要是“怎么训练参数”的技术，不限定任务。分类模型、reranker 和 LLM 理论上都可以使用参数高效微调，但实践中最常见的是 LLM 和 Transformer 类模型。

#### 5.2.4 QLoRA

QLoRA 可以理解为：

```text
4bit 量化加载基础模型 + LoRA adapter 训练
```

它主要解决大模型微调的显存问题。

优点：

- 可以用较小显存训练较大的 LLM。
- 保留 LoRA adapter 产物小的优势。

缺点：

- 训练链路更复杂。
- 依赖量化库和硬件支持。
- 调参和排错成本更高。

QLoRA 不是新的任务目标，它只是更省显存地做 LoRA。

### 5.3 工程实现工具

工程工具负责把数据读取、tokenize、训练循环、梯度更新、保存模型等流程跑起来。

| 工具 | 作用 |
|---|---|
| PyTorch | 底层张量计算、自动求导、训练循环 |
| Transformers | 加载模型、tokenizer、Trainer |
| PEFT | LoRA、QLoRA、Adapter 等参数高效微调 |
| TRL | SFTTrainer、DPOTrainer、PPOTrainer |
| SentenceTransformers | Embedding / reranker 训练 |
| FlagEmbedding | BGE embedding / reranker 训练 |
| LLaMA-Factory | LLM SFT、LoRA、QLoRA 的工具化训练 |

很多库底层仍然是 PyTorch，只是帮你封装了训练细节。

### 5.4 大概念：迁移学习

迁移学习是比微调更大的概念。

它指的是：

```text
把一个任务、数据或领域中学到的能力，迁移到另一个任务、数据或领域
```

现在常见的“预训练模型 + 微调”就是迁移学习的一种形式：

```text
通用语料预训练
-> 企业客服数据微调
```

关系可以理解为：

```text
迁移学习是大概念
微调是迁移学习的一种常见做法
```

迁移学习也不一定要更新参数。Prompt、RAG、冻结 encoder 只训练分类头，也都可以看成迁移已有能力到新任务的方式。

## 6. 不同模型微调时的主要区别

| 维度 | 分类模型 | Reranker | Embedding | 通用 LLM |
|---|---|---|---|---|
| 输入 | 单段文本 | query + passage | query / document | 指令、多轮消息、上下文 |
| 输出 | 类别 | 相关性分数或排序 | 向量 | 文本 |
| 常见数据 | text, label | query, positive, negative | 正负样本对 | messages / instruction-output |
| 常见 loss | Cross Entropy | Pairwise / Listwise / BCE | Contrastive | Token-level CE |
| 评估 | Accuracy / F1 | MRR / nDCG / Hit@K | Recall@K / MRR | 人工评分 / 任务成功率 |
| 难度 | 低 | 中 | 中高 | 高 |
| RAG 中价值 | 路由 | 精排 | 召回 | 回答生成 |

共同点：

- 都需要高质量数据。
- 都要划分 train / validation / test。
- 都要避免训练集泄漏到测试集。
- 都需要基线对比。
- 都要关注过拟合。

不同点：

- 标签形式不同。
- loss 不同。
- 评估指标不同。
- 训练成本不同。
- 上线风险不同。

## 7. 微调数据怎么来

常见数据来源：

| 来源 | 说明 |
|---|---|
| 人工标注 | 质量高，但成本高 |
| 业务日志 | 真实分布好，但需要清洗 |
| 离线评估集 | 适合快速实验，但规模通常小 |
| LLM 合成数据 | 生成快，但要人工抽检 |
| 用户反馈 | 最贴近真实效果，但冷启动难 |

RAG reranker 的数据构造常见方法：

```text
1. 收集 query
2. 用当前检索系统召回 TopK
3. 人工或规则标注哪些 chunk 能回答问题
4. 将能回答的作为 positive
5. 将主题相似但不能回答的作为 hard negative
6. 训练 reranker
7. 用独立测试集评估 Hit@K / MRR / nDCG
```

## 8. 微调和 RAG 的关系

RAG 和微调解决的问题不同。

RAG 更适合：

- 企业知识经常变化。
- 文档需要可追溯引用。
- 不同用户权限不同。
- 希望更新知识时不重新训练模型。

微调更适合：

- 稳定任务模式。
- 固定输出格式。
- 领域分类。
- 候选排序。
- 回答风格和偏好。

不要优先用微调把大量企业文档“记进模型”。这通常难维护，也很难保证更新及时和引用准确。

## 9. 推荐学习路线

建议按以下顺序学习：

```text
1. 分类模型微调
2. Reranker 微调
3. Embedding 微调
4. LLM SFT
5. LoRA / QLoRA
6. DPO / 偏好优化
```

原因：

- 分类任务最容易理解数据、标签、loss 和评估。
- Reranker 与 RAG 直接相关，收益清晰。
- Embedding 影响召回层，评估更复杂。
- LLM 微调数据成本和评估成本更高。
- LoRA / QLoRA 更偏工程训练技术，适合理解基础训练流程后再学。

## 10. 一个完整微调实验应包含什么

一次相对完整的微调实验至少应记录：

```text
基础模型
任务定义
数据来源
数据格式
训练集 / 验证集 / 测试集划分
训练方法
关键超参数
评估指标
基线结果
微调后结果
失败案例
上线方式
回滚方式
```

对于学习阶段，最重要的是保留对照实验：

```text
不微调的 baseline
微调后的结果
不同数据量的结果
不同超参数的结果
失败 case 对比
```

## 11. 常见误区

### 误区一：微调等于灌知识

微调更适合学习任务模式，而不是维护大量不断变化的知识。

### 误区二：微调一定比 prompt 好

如果问题只是输出格式不稳定，可能 prompt、schema 或后处理就够了。

### 误区三：微调最终 LLM 能解决 RAG 检索错误

如果检索片段错了，最终 LLM 微调可能只是更流畅地基于错误上下文回答。

### 误区四：LoRA 是一种任务

LoRA 是参数高效训练方法，不是任务。它可以服务于 SFT、分类、生成等不同任务。

### 误区五：RLHF 等于所有人工反馈学习

RLHF 是人工反馈学习的一种具体路线，但人工反馈也可以用于 SFT、DPO、数据筛选和评估。

### 误区六：强化学习和 RLHF 是同一个东西

强化学习是大类，RLHF 是其中一种使用人类反馈构造 reward 的方法。

### 误区七：训练集效果好就代表微调成功

微调必须看独立测试集和真实业务样本，否则很容易只是记住训练集。

## 12. 后续待补充

后续可以继续追加：

- 分类模型微调实战。
- Reranker 微调数据构造和 hard negative mining。
- LoRA / QLoRA 训练脚本结构。
- Hugging Face Transformers / PEFT / TRL 的常用接口。
- 微调数据清洗规范。
- 微调实验记录模板。
- 微调模型上线和回滚策略。
