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
| PEFT | LoRA、QLoRA、Adapter 等参数高效微调，详见 `docs/peft-lora-learning.md` |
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

### 3.3 Transformers 核心知识

Transformers 是 Hugging Face 提供的模型工程库。它把很多 NLP / 多模态模型统一成相似的使用方式，常见核心对象包括：

| 对象 | 作用 |
|---|---|
| Pipeline | 高度封装的任务流程 |
| Tokenizer | 文本和模型张量之间的转换器 |
| Model | 预训练模型主体 |
| Model Head | 面向具体任务的输出层 |
| Trainer | 高层训练流程封装 |
| Config | 模型结构和任务配置 |

#### 3.3.1 Pipeline

`pipeline` 是最上层封装。它把以下步骤包在一起：

```text
输入文本
-> tokenizer 编码
-> model 推理
-> 输出后处理
-> 返回人类更容易使用的结果
```

例如情感分类、文本生成、问答、NER 等任务都可以用 pipeline 快速调用。

概念示例：

```python
from transformers import pipeline

classifier = pipeline("sentiment-analysis")
result = classifier("This product is great.")
```

它适合快速体验和推理，不适合学习底层训练细节。因为它隐藏了 tokenizer 输出了什么、model 输出了什么、logits 如何后处理等关键步骤。

学习微调时，可以把 pipeline 看成：

```text
方便入口，而不是底层原理。
```

#### 3.3.2 Tokenizer

语言模型不能直接处理字符串，必须先把文本转成 token id。

Tokenizer 负责：

```text
文本切分
token 转 id
添加特殊符号
截断
padding
生成 attention mask
必要时生成 token type ids
```

常见输入：

```python
encoded = tokenizer(
    "申请权限需要谁审批？",
    "涉及财务、客户数据、生产环境的权限，需要系统负责人审批。",
    padding=True,
    truncation=True,
    max_length=512,
    return_tensors="pt",
)
```

常见输出：

| 字段 | 含义 |
|---|---|
| `input_ids` | token 对应的整数 id |
| `attention_mask` | 哪些位置是真实 token，哪些是 padding |
| `token_type_ids` | 区分句子 A / 句子 B，有些模型没有这个字段 |

可以通俗理解为：

```text
Tokenizer 把人类文本变成模型能计算的张量。
```

在 query-passage reranker 里，通常把 query 和 passage 作为句对输入：

```text
[CLS] query [SEP] passage [SEP]
```

实际特殊符号是否叫 `[CLS]`、`[SEP]`，取决于具体模型和 tokenizer。

#### 3.3.3 AutoTokenizer 和 AutoModel

Transformers 中经常看到 `AutoTokenizer`、`AutoModel`、`AutoModelForSequenceClassification`。

`Auto` 的意思是：

```text
根据模型目录里的 config 自动选择正确的类。
```

模型目录里通常有：

```text
config.json
tokenizer.json
tokenizer_config.json
special_tokens_map.json
model.safetensors 或 pytorch_model.bin
```

因此：

```python
tokenizer = AutoTokenizer.from_pretrained(model_path)
model = AutoModel.from_pretrained(model_path)
```

表示从本地目录或 Hugging Face 模型名加载 tokenizer 和模型。

`from_pretrained` 不只是“下载模型”，也可以从本地目录读取模型权重和配置。

#### 3.3.4 模型主体和模型头

你的理解是对的：模型头通常是为了适配具体任务接在预训练模型主体后面的层，常见是线性层或少量前馈层。

可以把 Transformer 模型拆成：

```text
预训练模型主体 backbone / encoder / decoder
+ 任务模型头 task head
```

不加模型头时，模型主要输出 hidden states：

```text
每个 token 的上下文表示
```

这些 hidden states 还不是具体任务结果。它们更像“模型理解后的中间表示”。

加上模型头后，hidden states 会被映射为任务输出：

| 任务 | 常见模型头输出 |
|---|---|
| 文本分类 | 每个类别的 logits |
| Reranker | query-passage 相关性分数 |
| Token 分类 | 每个 token 的标签 logits |
| 文本生成 | 下一个 token 的词表 logits |
| 问答抽取 | answer start / end logits |

例如分类模型可以理解为：

```text
文本
-> Transformer hidden states
-> 取 [CLS] 或 pooled 表示
-> Linear 分类头
-> logits
-> softmax
-> 类别概率
```

Reranker 可以理解为：

```text
query + passage
-> Transformer hidden states
-> 任务头
-> relevance score
```

#### 3.3.5 AutoModel 和 AutoModelForXxx 的区别

常见区别如下：

| API | 输出倾向 | 适合场景 |
|---|---|---|
| `AutoModel` | hidden states | 自己做 pooling、embedding、接自定义 head |
| `AutoModelForSequenceClassification` | 分类 / 打分 logits | 分类、reranker |
| `AutoModelForTokenClassification` | token 级 logits | NER、词性标注 |
| `AutoModelForCausalLM` | 词表 logits | 自回归文本生成 |
| `AutoModelForSeq2SeqLM` | 词表 logits | 翻译、摘要、encoder-decoder 生成 |
| `AutoModelForQuestionAnswering` | start/end logits | 抽取式问答 |

所以在 reranker 微调中使用：

```python
AutoModelForSequenceClassification.from_pretrained(...)
```

是因为 reranker 的输入是一个 query-passage 句对，输出是一个相关性分数或相关性 logits，这很接近“序列分类 / 句对打分”任务。

如果使用：

```python
AutoModel.from_pretrained(...)
```

通常还需要自己从 hidden states 中取表示，并额外定义打分头。

#### 3.3.6 模型输出、Hidden States、Logits 和后处理

Transformers 模型的返回值通常不是一个普通张量，而是一个类似字典的输出对象。不同任务的输出对象字段不同，常见字段包括：

| 字段 | 含义 |
|---|---|
| `loss` | 如果传入了 labels，模型可能直接返回训练 loss |
| `logits` | 模型头输出的未归一化分数 |
| `last_hidden_state` | 最后一层每个 token 的 hidden state |
| `hidden_states` | 每一层的 hidden states，通常需要配置 `output_hidden_states=True` |
| `attentions` | 注意力权重，通常需要配置 `output_attentions=True` |
| `past_key_values` | 生成任务中用于加速增量解码的缓存 |
| `start_logits` / `end_logits` | 抽取式问答中答案开始和结束位置分数 |

不是每个模型都会返回所有字段。使用 `AutoModel` 时，通常更关注 hidden states；使用 `AutoModelForXxx` 时，通常更关注任务头输出的 logits。

可以先按三层理解模型输出：

```text
hidden states：模型主体输出的中间表示
logits：模型头输出的未归一化任务分数
probability / label / token / text：后处理后的最终结果
```

##### 3.3.6.1 Hidden States 是什么

Hidden states 是 Transformer 对输入 token 计算后的上下文表示。

如果输入长度是 `seq_len`，隐藏维度是 `hidden_size`，那么常见形状是：

```text
last_hidden_state: [batch_size, seq_len, hidden_size]
```

其中：

```text
batch_size：一个 batch 中有多少条样本
seq_len：每条样本被 tokenizer 后有多少个 token
hidden_size：每个 token 的向量维度
```

Hidden states 本身通常不是最终答案。它们更像模型已经理解上下文后的“特征表示”。不同任务会从 hidden states 中取不同信息：

| 任务 | 常见做法 |
|---|---|
| 文本分类 | 取 `[CLS]` 或 pooled 表示，再接分类头 |
| Embedding | 对 token hidden states 做 pooling，得到句向量 |
| Token 分类 | 对每个 token 的 hidden state 接分类头 |
| 生成 | 用每个位置的 hidden state 预测下一个 token |

##### 3.3.6.2 Logits 是什么

Logits 是模型头输出的原始分数，通常还不是概率。

例如一个三分类模型输出：

```text
logits = [2.1, -0.4, 0.8]
```

这三个数字分别代表三个类别的相对分数。数字越大，表示模型越倾向于该类别。但它们不是概率，因为：

```text
可以为负数
总和不等于 1
没有经过归一化
```

经过 softmax 后才会变成概率分布：

```text
softmax([2.1, -0.4, 0.8]) -> [0.74, 0.06, 0.20]
```

此时才可以解释为：

```text
类别 0 概率约 74%
类别 1 概率约 6%
类别 2 概率约 20%
```

二分类或单分数 reranker 里，logits 可能只有一个数字：

```text
logits = [3.7]
```

这个数字可以经过 sigmoid 变成 0 到 1 之间的分数：

```text
sigmoid(3.7) -> 0.976
```

也可以不做 sigmoid，直接把原始 logit 当排序分数。因为排序只关心大小关系：

```text
score_a > score_b
```

##### 3.3.6.3 不同任务的 Logits 形状和含义

不同任务的 logits 形状不同，含义也不同。

| 任务 | 常见 logits 形状 | 含义 |
|---|---|---|
| 文本分类 | `[batch_size, num_labels]` | 每条文本属于每个类别的分数 |
| 二分类 / 相关性打分 | `[batch_size, 1]` 或 `[batch_size, 2]` | 相关 / 不相关，或一个相关性分数 |
| Reranker | `[batch_size, 1]` 更常见 | 每个 query-passage 对的相关性分数 |
| Token 分类 | `[batch_size, seq_len, num_labels]` | 每个 token 属于每个标签的分数 |
| 自回归生成 | `[batch_size, seq_len, vocab_size]` | 每个位置预测词表中下一个 token 的分数 |
| Seq2Seq 生成 | `[batch_size, target_seq_len, vocab_size]` | decoder 每个位置预测词表 token 的分数 |
| 抽取式问答 | `start_logits/end_logits: [batch_size, seq_len]` | 每个 token 作为答案开始 / 结束位置的分数 |

因此，不能脱离任务解释 logits。

同样是 `outputs.logits`：

```text
分类模型中，它代表类别分数
生成模型中，它代表词表中每个 token 的分数
reranker 中，它代表 query-passage 相关性分数
token 分类中，它代表每个 token 的标签分数
```

##### 3.3.6.4 后处理在做什么

后处理就是把模型原始输出变成人类或业务系统需要的形式。

常见后处理包括：

| 后处理 | 用途 |
|---|---|
| softmax | 把多分类 logits 转成概率 |
| sigmoid | 把单个 logit 转成 0 到 1 的分数 |
| argmax | 选择分数最高的类别 |
| top-k / top-p | 生成任务中选择候选 token |
| beam search | 生成任务中搜索更优 token 序列 |
| decode | 把 token ids 转回文本 |
| threshold | 判断分数是否超过业务阈值 |
| sorting | 按分数排序候选结果 |

分类任务：

```text
logits
-> softmax
-> 每个类别的概率
-> argmax
-> 最终类别
```

Reranker 任务：

```text
query + passage
-> logits / score
-> 按 score 从高到低排序
-> 取 TopN 片段
```

生成任务：

```text
logits
-> softmax 得到下一个 token 概率
-> greedy / sampling / beam search
-> token ids
-> tokenizer.decode
-> 文本
```

抽取式问答：

```text
start_logits / end_logits
-> 选择最可能的开始和结束位置
-> 截取原文 token
-> decode 成答案文本
```

在 reranker 场景里，很多时候不关心分数的绝对值是否可以解释为“概率”，而更关心排序是否正确：

```text
score(真正能回答的 chunk) > score(只是主题相关的 chunk)
```

这也是 pairwise loss 适合 reranker 的原因。它训练的不是“分数必须等于某个固定标签”，而是“正样本应该排在负样本前面”。

#### 3.3.7 Transformers 训练代码和普通 PyTorch 的关系

Transformers 没有改变深度学习训练的基本逻辑。它主要帮你解决：

```text
如何加载预训练模型
如何加载 tokenizer
如何组织模型输入
如何保存模型
如何复用已有任务头
```

底层仍然是熟悉的 PyTorch 流程：

```python
encoded = tokenizer(texts, return_tensors="pt", padding=True, truncation=True)
outputs = model(**encoded)
loss = compute_loss(outputs)
loss.backward()
optimizer.step()
scheduler.step()
optimizer.zero_grad()
```

如果使用 `Trainer`，这些循环会被进一步封装：

```text
你提供 model、dataset、training_args
Trainer 帮你执行训练、评估、保存和日志记录
```

手写训练循环更适合学习原理；`Trainer` 更适合常规工程训练；`pipeline` 更适合快速推理体验。

### 3.4 训练循环、梯度、优化器和学习率

不管是普通神经网络、Transformer 分类模型，还是 reranker 微调，训练底层流程都很相似：

```text
前向传播
-> 得到模型输出
-> 计算 loss
-> 反向传播计算梯度
-> 优化器更新参数
-> 学习率调度器调整学习率
-> 进入下一轮
```

对应到常见 PyTorch 代码：

```python
outputs = model(**inputs)
loss = compute_loss(outputs)
loss.backward()
optimizer.step()
scheduler.step()
optimizer.zero_grad()
```

#### 3.4.1 Loss 是什么

Loss 是训练目标的数值化表达。它衡量当前模型输出和期望目标之间的差距。损失计算公式可以转换为该拟合函数参数（模型参数）的函数，因此此时就可以转换为优化模型参数问题，使得模型损失最小（求出使得模型损失最小时的参数值，此时为最优参数值）

loss就是用来对参数求导或者偏导计算出梯度，利用梯度进行w（参数）的更新，学习率控制更新的步长

loss和学习率共同决定本次更新的w的变化大小

不同任务的 loss 不同：

| 任务 | 常见 loss | 目标 |
|---|---|---|
| 分类 | Cross Entropy | 正确类别概率更高 |
| Reranker pairwise 排序 | `-log(sigmoid(pos - neg))` | 正样本分数高于负样本 |
| Embedding 对比学习 | Contrastive / Triplet Loss | 相关向量更近，不相关向量更远 |
| LLM SFT | Token-level Cross Entropy | 每个位置预测正确 token |

Loss 越小，通常表示当前 batch 上模型越符合训练目标。但训练不是简单地“loss 大就更新，loss 小就不更新”。只要执行了反向传播和优化器更新，参数就会根据梯度发生变化。

#### 3.4.2 梯度是什么

梯度可以理解为：

```text
loss 对某个参数变化的敏感程度和方向。loss对某个参数求导后得到的就是梯度（梯度本身指的是loss上升最快的方向，因此在梯度下降公式中前面要乘 负号，使其沿着下降最快的方向更新）
```

```
d(loss)/dw的结果（梯度）在数学上表示：（当 w 变动时，loss 是变大还是变小，变得有多快。）
梯度是正数，w 增大，会让 loss 增大，所以为了让 loss 下降，w 应该往反方向，也就是变小
梯度是负数，w 增大，会让 loss 下降，所以为了让 loss 下降，w 应该增大
这也就是要向梯度的反方向更新的原因，因此，梯度下降公式的负号就可以保证无论梯度是正/负，都能向反方向更新w
```

最简单的一维例子：

```text
loss = (w - 3)^2
```

当：

```text
w = 0 ，1
loss = 9， 4
梯度是：d(loss)/dw = 2(w - 3) = -6， -4
```

梯度为负，表示如果 `w` 增大，loss 才会下降。梯度下降的更新公式是：

```text
w = w - learning_rate * gradient
```

如果学习率是 `0.1`：

```text
w = 0 - 0.1 * (-6) = 0.6
```

`w` 从 0 往 3 靠近，loss 变小。

当模型已经接近较优位置时：

```text
w = 2.9
loss = 0.01
gradient = -0.2
```

仍然会更新：

```text
w = 2.9 - 0.1 * (-0.2) = 2.92
```

但更新幅度更小，因为梯度更小。

所以更准确的理解是：

```text
loss 小时也可能更新。
但如果模型已经接近最优点，梯度通常也会变小，参数更新幅度自然变小。
```

#### 3.4.3 反向传播做了什么

`loss.backward()` 会触发 PyTorch 自动求导。

它做的事情是：

```text
从 loss 出发
沿着计算图反向计算
得到每个可训练参数对 loss 的梯度
把梯度存到参数的 .grad 上
```

它不会直接更新参数。

可以理解为：

```text
loss.backward() 负责算“每个参数应该往哪个方向改”
optimizer.step() 负责真的改参数
```

#### 3.4.4 学习率是什么

学习率控制每次参数更新的步长。

基础梯度下降可以写成：

```text
参数 = 参数 - learning_rate * gradient
```

学习率太大：

```text
容易跨过最优点，训练震荡甚至发散。
```

学习率太小：

```text
更新很慢，训练时间长，也可能看起来学不动。
```

在 Transformer 微调中，学习率通常会比较小，例如：

```text
1e-5
2e-5
5e-5
```

因为预训练模型已经有大量已有能力，微调时通常希望温和调整，而不是大幅破坏原有参数。

#### 3.4.5 优化器是什么

优化器负责根据梯度更新参数。

最基础的 SGD 是：

```text
参数 = 参数 - learning_rate * gradient
```

但实际训练 Transformer 时常用 AdamW。AdamW 会维护额外状态，例如：

```text
一阶动量：最近梯度方向的趋势
二阶动量：最近梯度大小的变化
weight decay：参数衰减，降低过拟合风险
```

所以 AdamW 不是只看当前一步的梯度，而是结合历史梯度趋势更新参数。

需要注意：

```text
梯度由 loss.backward() 计算
参数由 optimizer.step() 更新
```

优化器不是负责“算梯度”的，它负责“用梯度改参数”。

#### 3.4.6 Scheduler 是什么

Scheduler 是学习率调度器。它负责在训练过程中改变 optimizer 使用的 learning rate。

Transformer 微调常见策略是 linear warmup + decay：

warmup ：作用在学习率调度上，控制训练前期学习率逐步升高。例如warmup为0.1，total_steps=1000，那么前100step学习率逐步提高，之后再按Scheduler 变化

```text
训练前期：学习率从 0 慢慢升高，避免刚开始更新过猛
训练后期：学习率逐渐下降，让模型收敛更稳定
```

因此可以这样区分：

```text
optimizer.step()：根据当前学习率和梯度更新参数
scheduler.step()：调整下一步要使用的学习率
```

不是所有训练都必须使用 scheduler，但在 Transformer 微调里它很常见。

#### 3.4.7 为什么每一步都更新参数

训练过程中，只要执行：

```python
loss.backward()
optimizer.step()
```

参数就会更新。不是只有 loss 很大时才更新。

区别在于：

```text
如果模型错得离谱，loss 通常较大，梯度也可能较大，参数更新更明显。
如果模型已经做得很好，loss 通常较小，梯度也可能较小，参数更新更轻微。
```

但 loss 大小和梯度大小不是永远简单等价。真正决定更新方向和幅度的是：

```text
梯度
学习率
优化器状态
```

#### 3.4.8 对应到当前 reranker 微调

当前 pairwise reranker 微调的核心目标是：

```text
positive_score > negative_score
```

代码逻辑是：

```python
positive_scores = compute_scores(model, positive_inputs)
negative_scores = compute_scores(model, negative_inputs)
loss = -logsigmoid(positive_scores - negative_scores).mean()
```

如果模型已经让：

```text
positive_score >> negative_score
```

那么：

```text
positive_score - negative_score 很大
sigmoid(diff) 接近 1
-log(sigmoid(diff)) 接近 0
loss 很小
梯度也会变小
```

如果模型错误地让：

```text
positive_score <= negative_score
```

那么：

```text
diff 小于或接近 0
loss 变大
梯度会推动模型提高 positive_score、降低 negative_score
```

因此，训练不是直接告诉模型“这个分数必须等于 1，那个分数必须等于 0”，而是在不断推动模型学会排序关系：

```text
同一个 query 下，能回答问题的 chunk 应该排在不能回答的 chunk 前面。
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

和 reranker 最大的区别是：

```text
reranker：query 和 passage 一起输入模型，输出一个相关性分数。
embedding：query 和 passage 分别输入模型，分别得到向量，再用向量相似度判断相关性。
```

也就是说，reranker 通常是 cross-encoder 思路：

```text
model(query, passage) -> score
```

embedding 模型通常是 bi-encoder / dual-encoder 思路：

```text
query_encoder(query) -> query_vector
doc_encoder(doc) -> doc_vector
similarity(query_vector, doc_vector) -> score
```

很多实现里 query encoder 和 doc encoder 会共享同一个基础模型，只是输入文本不同。

#### 4.3.1 为什么 RAG 需要 embedding 微调

RAG 的第一步通常是召回：

```text
用户问题 -> query embedding -> 向量库相似度搜索 -> TopK 文档片段
```

如果 embedding 模型不懂业务表达，就可能出现：

```text
用户说“账号登不上”
文档写“账户登录失败处理流程”
模型没有把它们拉近
```

embedding 微调的目标就是让模型学会：

```text
业务里表达不同但语义相同的文本应该更近
表面相似但不能回答问题的文本应该更远
```

它影响的是召回层。召回层如果漏掉正确片段，后面的 reranker 和 LLM 通常很难补回来。

#### 4.3.2 常见数据格式

最简单的正样本格式：

```json
{
  "query": "账号锁定多久恢复？",
  "positive": "普通密码错误导致的账号锁定会在三十分钟后自动解除。"
}
```

带负样本格式：

```json
{
  "query": "账号锁定多久恢复？",
  "positive": "普通密码错误导致的账号锁定会在三十分钟后自动解除。",
  "negative": "电子普通发票通常会发送到申请邮箱。"
}
```

也可以叫：

```text
anchor：锚点文本，通常是 query
positive：语义相关文本
negative：语义不相关文本
```

对于检索任务，常见关系是：

```text
anchor = 用户问题
positive = 能回答该问题的文档片段
negative = 不能回答该问题的文档片段
```

#### 4.3.3 普通负样本和 hard negative

普通负样本通常和 query 明显无关：

```text
query：账号锁定多久恢复？
negative：发票如何报销？
```

这种样本容易区分，对模型提升有限。

Hard negative 是“看起来相关，但不能回答问题”的负样本：

```text
query：账号锁定多久恢复？
hard negative：账号权限申请需要直属负责人审批。
```

它们可能都和“账号”有关，但只有 positive 能回答“多久恢复”。

Hard negative 对 embedding 微调很重要，因为它能训练模型学会更细的业务语义边界。

#### 4.3.4 常见 loss 的直觉

Embedding 微调常见的不是“预测一个类别”，而是“调整向量空间”。

模型本身输出的是向量：

```text
query -> q_vector
positive -> p_vector
negative -> n_vector
```

相似度通常由训练代码或框架计算：

```text
sim(q_vector, p_vector)
sim(q_vector, n_vector)
```

loss 的作用不是要求某个向量必须等于某个固定数值，而是监督向量之间的关系：

```text
sim(query, positive) 应该更大
sim(query, negative) 应该更小
```

所以 embedding 微调里的 loss 可以理解为：

```text
用正负样本关系约束模型生成向量的方式。
```

训练时也不是直接永久移动某一次已经生成的向量，而是通过反向传播更新模型参数。参数更新后，同一段文本再次输入模型时，会生成位置更合适的新向量。

Contrastive Loss 的直觉是：

```text
正样本距离更近
负样本距离更远
```

Triplet Loss 的直觉是：

```text
similarity(anchor, positive) 应该大于 similarity(anchor, negative)
而且最好大出一个 margin
```

这里的 margin 是“目标最小差距”，完整解释见后文 `5.1.7 Margin`。

可以粗略写成：

```text
loss = max(0, margin - sim(anchor, positive) + sim(anchor, negative))
```

如果 positive 已经比 negative 明显更相似，loss 就趋近于 0。

Multiple Negatives Ranking Loss 的直觉是：

```text
一个 batch 里，每个 query 对应自己的 positive。
同一个 batch 里其他样本的 positive，可以临时当作当前 query 的 negative。
```

例如 batch 里有三组样本：

```text
q1 -> p1
q2 -> p2
q3 -> p3
```

训练时会希望：

```text
q1 最接近 p1，而不是 p2 / p3
q2 最接近 p2，而不是 p1 / p3
q3 最接近 p3，而不是 p1 / p2
```

也可以想象成一个相似度矩阵：

```text
        p1    p2    p3
q1     0.8   0.3   0.2
q2     0.4   0.7   0.3
q3     0.2   0.5   0.9
```

理想状态是对角线分数最大：

```text
q1 对应 p1
q2 对应 p2
q3 对应 p3
```

如果 `q1` 更像 `p2` 而不是 `p1`，loss 就会变大。反向传播后，模型参数会被更新，使 `q1` 后续生成的向量更靠近 `p1`，并远离 batch 中其他 positive。

这种方式很常见，因为它不需要为每个 query 显式准备很多 negative，但对 batch 内样本质量有要求。

#### 4.3.5 相似度怎么计算

Embedding 检索常见相似度包括：

| 相似度 | 含义 |
|---|---|
| Cosine Similarity | 看两个向量方向是否接近 |
| Dot Product | 向量点积，受方向和长度共同影响 |
| Euclidean Distance | 欧氏距离，距离越小越相似 |

向量库里使用哪种距离，需要和 embedding 模型训练时的相似度假设尽量一致。

如果训练时优化的是 cosine similarity，但向量库用的是另一种距离，效果可能会受影响。

#### 4.3.6 常见工程库

Embedding 微调常见工具包括：

| 工具 | 常见用途 |
|---|---|
| SentenceTransformers | 通用 embedding / sentence similarity 训练 |
| FlagEmbedding | BGE 系列 embedding / reranker 训练 |
| Transformers + 自定义训练循环 | 自己控制 pooling、loss、batch 结构 |

SentenceTransformers 中常见对象包括：

```text
SentenceTransformer：加载和训练 embedding 模型
InputExample：组织训练样本
losses.MultipleNegativesRankingLoss：常见对比学习 loss
evaluator：评估 embedding 检索或相似度效果
```

概念代码大致是：

```python
from sentence_transformers import SentenceTransformer, InputExample, losses
from torch.utils.data import DataLoader

model = SentenceTransformer(model_path)

train_examples = [
    InputExample(texts=["账号锁定多久恢复？", "账号锁定会在三十分钟后自动解除。"]),
    InputExample(texts=["临时权限最长多久？", "临时权限原则上不超过三十天。"]),
]

train_dataloader = DataLoader(train_examples, batch_size=16, shuffle=True)
train_loss = losses.MultipleNegativesRankingLoss(model)

model.fit(
    train_objectives=[(train_dataloader, train_loss)],
    epochs=1,
)
```

这段代码背后的关键不是 API 名称，而是：

```text
把 query 和 positive 编成向量
计算 batch 内相似度矩阵
让每个 query 更接近自己的 positive
让它远离 batch 里的其他 positive
```

#### 4.3.7 Embedding 微调怎么评估

Embedding 模型主要影响召回，所以评估重点通常是：

```text
正确文档是否能被召回
正确文档是否排在更靠前的位置
```

常见指标包括：

| 指标 | 含义 |
|---|---|
| Recall@K | 正确片段是否出现在 TopK 里 |
| Hit@K | TopK 中是否至少命中一个正确片段 |
| MRR | 第一个正确片段排名越靠前越好 |
| nDCG | 综合考虑相关性等级和排序位置 |

和 reranker 不同，embedding 微调失败的风险更靠前：

```text
embedding 召回不到正确片段 -> reranker 没机会排序 -> LLM 没上下文可用
```

所以 embedding 微调上线前，一定要和原 embedding 模型做离线对比，而不是只看训练 loss。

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

#### 5.1.4 负样本策略

负样本策略是在决定：

```text
negative 从哪里来？
negative 难度多大？
negative 有没有可能其实是正确答案？
```

它常见于 embedding、reranker、对比学习和检索相关微调任务。

负样本不是绝对“没用”的文本，而是：

```text
在当前 query 下，它不如 positive 合适。
```

同一个片段对 A 问题可能是 negative，对 B 问题可能就是 positive。

Easy negative 是明显无关的负样本：

```text
query：账号锁定多久恢复？
positive：账号锁定三十分钟后解除。
negative：发票开具后发送到邮箱。
```

它的作用是训练模型区分大主题，例如“账号问题”和“发票问题”。缺点是太简单，模型很快就能学会，继续增加这类样本的收益有限。

Hard negative 是主题相近但不能回答当前问题的负样本：

```text
query：账号锁定多久恢复？
positive：账号锁定三十分钟后解除。
hard_negative：账号风险限制登录需要安全团队审核。
```

它的作用是训练模型区分细粒度边界，例如：

```text
账号锁定多久恢复
!=
账号风险限制登录怎么处理
```

Hard negative 通常训练价值更高，但也更危险，因为它更容易混入 false negative。

False negative 是被当成 negative，但其实能回答问题的样本：

```text
query：账号锁定多久恢复？
negative：连续输错五次密码后，账号会锁定三十分钟。
```

这类样本的训练信号是反的，会把模型往错误方向推：

```text
正确内容被训练成应该远离 query。
```

In-batch negative 是 Multiple Negatives Ranking Loss 常用方式。

一个 batch 中有：

```text
q1 -> p1
q2 -> p2
q3 -> p3
```

对 `q1` 来说：

```text
p1 是 positive
p2 / p3 被临时当成 negative
```

优点是不用显式构造 negative，一个 batch 自动产生多个负样本。风险是 batch 内其他 positive 可能也能回答当前 query，从而变成 false negative。

Mined negative 是通过模型或检索系统挖出来的负样本：

```text
1. 用当前 embedding / BM25 / hybrid search 检索 TopK
2. 去掉已知 positive
3. 将排名靠前但不正确的结果作为 hard negative
```

它贴近模型当前真实错误，训练价值高；但 TopK 里也可能有漏标的正确答案，所以通常需要规则过滤或人工抽检。

实践中常见组合是：

```text
少量 easy negative：保证基础主题区分能力
更多 hard negative：训练细粒度边界
过滤 false negative：避免错误训练信号
周期性 mined negative：让训练关注模型当前弱点
```

一句话总结：

```text
easy negative 教模型分主题；
hard negative 教模型分细节；
false negative 会把模型教歪；
in-batch negative 高效但依赖 batch 质量；
mined negative 贴近真实错误，但需要防漏标。
```

#### 5.1.5 DPO / 偏好优化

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

#### 5.1.6 强化学习与 RLHF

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

#### 5.1.7 Margin

Margin 可以理解为“正样本和负样本之间的差距”。

它常见于排序、检索、embedding 对比学习、度量学习和偏好比较任务中。

学习时要区分两种 margin。

Actual margin 是模型当前算出来的实际分数差。

在 reranker 里常见写法是：

```python
margins = positive_scores - negative_scores
```

在 embedding 评估里常见写法是：

```python
margins = positive_similarities - negative_similarities
```

它表示：

```text
模型当前认为 positive 比 negative 好多少。
```

例如：

```text
positive_score = 0.72
negative_score = 0.60
actual_margin = 0.12
```

actual margin 是观测值。它可以用于计算 loss，也可以作为评估指标。

Target margin 是人为设定的目标最小差距，通常是超参数。

例如 TripletLoss 中：

```python
triplet_margin = 0.05
```

它表示：

```text
positive 至少要比 negative 好 0.05。
```

如果使用相似度理解，可以写成：

```text
sim(query, positive) >= sim(query, negative) + target_margin
```

如果实际差距不够，loss 就会惩罚模型：

```text
actual_margin = 0.02
target_margin = 0.05
loss 仍然大于 0
```

如果实际差距已经足够，loss 会变小，甚至为 0：

```text
actual_margin = 0.10
target_margin = 0.05
loss 接近 0
```

Margin 本身不是训练循环的停止开关。

训练是否继续通常由这些因素控制：

```text
epochs
max_train_steps
early stopping
validation loss
评估指标是否改善
```

Margin 可以作为评估指标或 early stopping 的参考，但默认不会自动决定训练是否结束。

Margin 主要出现在“比较关系”任务中：

| 任务 | 是否常见 margin |
|---|---|
| Pairwise reranker | 常见 actual margin |
| Triplet embedding | 常见 actual margin 和 target margin |
| Contrastive learning | 常见 margin 或类似距离阈值 |
| 度量学习 | 常见 |
| DPO / 偏好优化 | 有类似“偏好差距”的思想，但形式不同 |
| 普通分类 | 通常没有显式 margin |
| 普通回归 | 通常没有显式 margin |
| LLM SFT | 通常没有显式 margin |

普通分类任务里，训练通常是：

```text
logits -> softmax -> cross entropy
```

虽然也可以分析正确类别 logit 和错误类别 logit 的差距，但普通训练代码里通常不会专门把它叫 margin。

一句话总结：

```text
actual margin 是模型实际拉开的差距；
target margin 是训练时要求至少拉开的差距；
margin 主要服务于对比、排序、检索和度量学习任务。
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

### 6.1 数据格式、监督信号和 loss 的关系

训练数据的构造方式不同，模型要学习的监督信号不同，loss 的计算方式也会不同。

可以按这条链路理解：

```text
任务决定监督信号
监督信号决定数据格式
数据格式决定 batch 怎么构造
batch 决定模型输入
模型输出 + 监督信号 决定 loss
loss 决定参数如何更新
```

所以数据格式不是完全随意的。更准确地说：

```text
数据字段名可以按工程习惯设计。
但数据必须能表达清楚训练目标，并能被代码转换成模型输入和 loss 所需的标签或关系。
```

也就是说，格式可以自定义，但必须满足三件事：

```text
1. 模型能吃进去。
2. loss 能算出来。
3. 监督信号表达清楚。
```

#### 6.1.1 常见任务的数据格式和 loss

很多常见任务都有约定俗成的数据格式和 loss。不同库的字段名可能不同，但背后的监督信号通常类似。

| 任务 | 常见数据格式 | 监督信号 | 常见模型输出 | 常见 loss |
|---|---|---|---|---|
| 文本分类 | `text, label` | 这段文本属于哪个类别 | `[batch_size, num_labels]` logits | Cross Entropy |
| 二分类 | `text, label=0/1` | 正类或负类 | `[batch_size, 1]` 或 `[batch_size, 2]` logits | BCEWithLogits / Cross Entropy |
| Token 分类 | `tokens, token_labels` | 每个 token 的标签 | `[batch_size, seq_len, num_labels]` logits | Cross Entropy |
| 语言模型 / RNN 下一个词预测 | `input_ids, target_ids` | 下一个 token 是什么 | `[batch_size, seq_len, vocab_size]` logits | Token-level Cross Entropy |
| LLM SFT | `messages` 或 `instruction, output` | 在每个位置生成目标回答 token | `[batch_size, seq_len, vocab_size]` logits | Token-level Cross Entropy |
| Pointwise reranker | `query, passage, label` | 这个 passage 是否相关 | `[batch_size, 1]` score/logit | BCEWithLogits |
| Pairwise reranker | `query, positive, negative` | positive 应排在 negative 前面 | `pos_score, neg_score` | `-logsigmoid(pos - neg)` |
| Embedding 对比学习 | `query, positive, negative` | 相关文本向量更近，不相关更远 | 向量表示 | Contrastive / Triplet / Multiple Negatives Ranking Loss |
| 偏好学习 / DPO | `prompt, chosen, rejected` | chosen 优于 rejected | chosen/rejected 的 token logprob | DPO loss |

#### 6.1.2 为什么 RNN 训练看起来更像“预测值 vs 真实值”

以前学习 RNN 做下一个词预测时，通常是：

```text
输入：我 喜欢 打
真实值：台球
模型输出：词表 logits
loss：CrossEntropy(logits, target_token_id)
```

这里的真实值是显式标签：

```text
target_token_id
```

所以它看起来非常像：

```text
预测值 vs 真实值
```

文本分类也是类似：

```text
模型输出 logits
真实标签 label
loss = CrossEntropy(logits, label)
```

#### 6.1.3 为什么 pairwise reranker 不是显式 label

当前 reranker 微调数据是：

```json
{
  "query": "账号锁定多久恢复？",
  "positive": "账号锁定三十分钟后自动解除。",
  "negative": "员工离职时账号会停用。"
}
```

这里没有写：

```text
positive_label = 1
negative_label = 0
```

但它并不是没有真实监督信号。它的监督信号隐含在字段关系里：

```text
positive 应该比 negative 更相关。
```

因此 loss 不是：

```text
模型输出 vs 某个显式类别标签
```

而是：

```text
模型输出的两个分数之间，是否满足正确排序关系。
```

代码中：

```python
loss = -logsigmoid(positive_score - negative_score)
```

等价于训练模型学会：

```text
positive_score > negative_score
```

如果想改成更接近 RNN / 分类的形式，也可以构造 pointwise 数据：

```json
{"query": "账号锁定多久恢复？", "passage": "账号锁定三十分钟后自动解除。", "label": 1}
{"query": "账号锁定多久恢复？", "passage": "员工离职时账号会停用。", "label": 0}
```

然后使用：

```text
BCEWithLogitsLoss(score, label)
```

这就是更典型的：

```text
预测值 vs 真实标签
```

#### 6.1.4 数据格式能自定义到什么程度

数据格式一般有两层：

```text
原始数据格式：你保存在 json/jsonl/csv 里的字段。
训练 batch 格式：真正喂给模型和 loss 的 tensor。
```

原始数据字段名可以自定义，例如：

```json
{
  "question": "...",
  "good_chunk": "...",
  "bad_chunk": "..."
}
```

但训练前必须把它转换成代码需要的格式：

```text
query -> question
positive -> good_chunk
negative -> bad_chunk
```

如果使用某些框架，字段名和格式会更固定。例如：

```text
Transformers Trainer 通常需要 dataset 能输出 input_ids、attention_mask、labels。
SentenceTransformers / CrossEncoder 有自己的 InputExample 或样本格式。
FlagEmbedding 官方训练脚本也会要求特定 jsonl 格式。
TRL / DPOTrainer 通常要求 prompt、chosen、rejected。
```

所以实践中可以这样判断：

```text
自己手写训练循环：原始数据格式更自由，但你要自己写转换逻辑和 loss。
使用高层训练框架：格式更受框架约束，但训练流程更省事。
```

关键不是字段名是否固定，而是：

```text
最终 batch 中必须有模型输入。
最终 loss 中必须拿得到监督信号。
```

### 6.2 微调评估体系

微调评估的核心问题不是“loss 有没有下降”，而是：

```text
模型在目标任务上是否真的变好？
这个提升是否可信？
这个模型是否值得上线或接入业务链路？
```

评估通常分成几个层级：

```text
训练 loss：模型是否更适应训练目标
验证集指标：是否泛化到未参与训练的数据
任务指标：是否完成具体任务，例如 F1、MRR、Recall@K
业务指标：是否改善真实流程，例如回答准确率、工具调用成功率
线上指标：用户反馈、失败率、延迟、成本、回滚率
```

训练 loss 很重要，但它只说明模型在当前 loss 定义下变好，不等于真实任务一定变好。尤其是 RAG、排序、embedding 和 LLM SFT，训练目标和业务目标之间经常隔着一层或多层系统逻辑。

#### 6.2.1 分类模型看什么指标

分类模型常见指标：

| 指标 | 含义 | 适合关注的场景 |
|---|---|---|
| Accuracy | 总体预测正确比例 | 类别比较均衡、错误代价接近 |
| Precision | 预测为某类时有多少是真的 | 更怕误判 |
| Recall | 真实某类中有多少被找回 | 更怕漏判 |
| F1 | Precision 和 Recall 的折中 | 类别不均衡或需要综合判断 |
| Confusion Matrix | 哪些类别被混淆 | 分析错误模式 |

最关键通常不是单看 accuracy，而是看：

```text
F1
关键类别的 Precision / Recall
Confusion Matrix
```

例如意图路由中，如果“需要人工确认”的请求漏判代价很高，就应该重点看该类的 recall；如果误触发工具代价很高，就应该重点看 precision。

#### 6.2.2 Reranker 看什么指标

Reranker 的目标是把更相关的候选排到更前面。

常见指标：

| 指标 | 含义 |
|---|---|
| Pairwise Accuracy | positive 是否排在 negative 前面 |
| Average Margin | positive 分数平均高出 negative 多少 |
| MRR | 第一个正确结果排名越靠前越好 |
| nDCG@K | 考虑相关性等级和排序位置 |
| Hit@K | TopK 中是否命中至少一个正确结果 |
| Recall@K | TopK 中召回了多少正确结果 |

训练阶段可以看：

```text
pairwise accuracy
average margin
validation loss
```

但真实检索排序更应该看：

```text
MRR
nDCG@K
Hit@K
Recall@K
```

原因是 pairwise accuracy 只说明“这一个 positive 是否高于这一个 negative”，不一定代表完整候选列表排序更好。RAG 场景最终关心的是正确片段是否进入前几名。

#### 6.2.3 Embedding 模型看什么指标

Embedding 模型影响召回层。它的任务不是直接回答问题，而是让正确文档更容易被召回。

样本级指标：

| 指标 | 含义 |
|---|---|
| Triplet Accuracy | positive 是否比 negative 更接近 query |
| Average Margin | positive 相似度平均高出 negative 多少 |
| Average Positive Similarity | query 和 positive 的平均相似度 |

检索级指标：

| 指标 | 含义 |
|---|---|
| Recall@K | 正确片段是否出现在 TopK |
| Hit@K | TopK 是否至少命中一个正确片段 |
| MRR | 第一个正确片段排名是否靠前 |
| nDCG@K | 多级相关性排序质量 |

最关键通常是：

```text
Recall@K
Hit@K
MRR
```

Triplet accuracy 和 margin 可以帮助理解训练方向，但不能直接证明 RAG 召回变好。一个 embedding 模型即使在小批 triplet 上表现更好，也可能在完整知识库检索中没有提升。

#### 6.2.4 LLM SFT 看什么指标

LLM SFT 的评估最复杂，因为输出通常是开放文本。

常见指标：

| 指标 | 含义 |
|---|---|
| 格式正确率 | JSON、Markdown、工具调用参数是否符合要求 |
| 任务成功率 | 是否完成目标任务 |
| 事实一致性 | 是否忠于给定上下文或知识片段 |
| 引用准确率 | RAG 场景中引用是否正确 |
| 人工偏好 / Win Rate | 新模型相对 baseline 是否更受偏好 |
| 安全与合规失败率 | 是否输出不应输出的内容 |

LLM SFT 不应该只看：

```text
training loss
eval loss
```

更应该结合：

```text
任务成功率
格式正确率
事实一致性
人工偏好或 win rate
```

在企业助手场景中，一个 loss 更低的模型，如果更容易编造、引用错误或不按工具协议输出，就不应该上线。

#### 6.2.5 数据集划分和泄漏

常见数据集划分：

| 集合 | 作用 |
|---|---|
| Train | 用来更新模型参数 |
| Validation / Eval | 用来调参、选模型、观察泛化 |
| Test | 最终评估，尽量只使用一次 |

关键原则是：

```text
评估集不能泄漏训练集信息。
```

常见泄漏包括：

- 同一个问题的改写版本同时出现在 train 和 eval。
- 同一个文档片段同时作为 train positive 和 eval positive。
- 同一个 case 的多个样本被拆到不同集合。
- 用 eval 集反复调参，最后又把它当最终 test。

对于 RAG / reranker / embedding，通常更建议按 case 或 query 维度切分，而不是按单条样本随机切分。否则同一个 query 的 positive 和 negative 可能同时进入训练集和评估集，使指标虚高。

#### 6.2.6 为什么 loss 下降不等于业务效果提升

Loss 是训练目标，业务指标是最终目标。两者相关，但不等价。

可能出现：

```text
loss 下降，但 Recall@K 不变
pairwise accuracy 上升，但 nDCG@K 下降
eval loss 变低，但回答事实一致性变差
格式 loss 变好，但真实用户任务成功率不变
```

原因包括：

- 训练数据和真实数据分布不同。
- loss 只优化局部目标，业务指标依赖完整系统链路。
- 评估集太小，指标波动大。
- 负样本存在 false negative。
- 模型过拟合训练样本。
- 后处理、检索、工具调用等系统环节抵消了模型收益。

因此，评估时要把指标分层看：

```text
loss 用来判断训练是否正常
验证集指标用来判断是否泛化
任务指标用来判断模型能力是否提升
业务指标用来判断是否值得接入系统
```

#### 6.2.7 实验结果是否可信

一次微调实验至少要有 baseline。

Baseline 是没有当前改动前的基准，例如：

```text
原始模型
旧版本模型
只用 prompt 的方案
不使用 reranker 的方案
```

Ablation study 是一次只改变一个因素，判断这个因素是否真的贡献了提升。例如：

```text
只换 loss，不换数据
只换数据，不换模型
只加 hard negative，不改其他参数
只加 LoRA，不改训练集
```

多随机种子用于判断结果是否只是偶然波动。小数据实验尤其需要谨慎，因为一次训练结果可能受以下因素影响：

```text
随机初始化
样本顺序
batch 组合
train / eval 切分
负样本采样
```

比较可信的结论通常需要：

```text
有 baseline
有独立 eval / test
关键指标提升方向一致
失败 case 没有明显恶化
多次运行或更多数据后仍然成立
```

#### 6.2.8 上线前还要看什么

模型离线指标变好，不代表可以直接上线。

上线前还要考虑：

| 维度 | 需要确认 |
|---|---|
| 延迟 | 新模型是否明显变慢 |
| 成本 | 推理成本、显存、CPU/GPU 占用 |
| 兼容性 | 向量维度、tokenizer、模型格式是否兼容 |
| 回滚 | 新模型异常时是否能快速切回旧模型 |
| 监控 | 是否能观察失败率、命中率、用户反馈 |
| 权限与安全 | 是否会输出不该输出的信息 |

企业场景中，推荐的上线顺序通常是：

```text
离线评估
灰度或 shadow test
小流量验证
监控关键指标
保留回滚方案
再扩大使用范围
```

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
- PEFT / LoRA / QLoRA 学习笔记：`docs/peft-lora-learning.md`。
- Hugging Face Transformers / PEFT / TRL 的常用接口。
- 微调数据清洗规范。
- 微调实验记录模板。
- 微调模型上线和回滚策略。
