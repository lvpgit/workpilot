# PEFT / LoRA / QLoRA 学习笔记

## 1. 文档目的

本文档用于理解“部分参数微调”相关概念，重点讲清楚：

```text
全量微调和部分参数微调有什么区别
LoRA 到底训练了哪些参数
PEFT 库解决什么问题
QLoRA 和 LoRA 的区别
adapter 保存的是什么
推理时 base model 和 adapter 怎么组合
```

本文不追求覆盖所有论文细节，先建立能指导代码实验的工程理解。

## 2. 全量微调 vs 部分参数微调

全量微调是：

```text
加载预训练模型
用任务数据训练
更新模型的大部分或全部参数
保存完整模型权重
```

优点：

- 适配能力强。
- 对任务差异较大的场景更灵活。

缺点：

- 显存占用高。
- 训练产物大。
- 更容易破坏原模型已有能力。
- 多个任务要保存多份完整模型。

部分参数微调是：

```text
冻结大部分预训练参数
只训练少量新增参数或少数指定参数
保存这些少量可训练参数
```

常见方式：

| 方法 | 核心思路 |
|---|---|
| 冻结 backbone，只训练 head | 只更新分类头 / 打分头 |
| Adapter | 在模型层中插入小模块，只训练小模块 |
| Prefix / Prompt Tuning | 训练一段连续向量作为软提示 |
| LoRA | 给线性层加低秩增量矩阵，只训练增量 |
| QLoRA | 量化加载基础模型，再训练 LoRA adapter |

部分参数微调的目标不是让模型能力凭空变强，而是用更低成本让模型适配某个任务或领域。

### 2.1 不同部分参数微调方法在训练什么

部分参数微调是一个大类，不等于 LoRA。不同方法训练的参数位置并不一样：

| 方法 | 是否新增参数 | 主要训练什么 | 常见插入 / 作用位置 |
|---|---|---|---|
| 只训练 head | 通常不新增，或新增任务头 | 分类头、打分头、LM head | 模型输出端 |
| 冻结部分层 | 不新增 | 被解冻的原模型层 | 指定 Transformer 层 |
| BitFit | 不新增 | bias 参数 | 原模型各层 bias |
| LayerNorm tuning | 不新增 | LayerNorm 的 gamma / beta | LayerNorm |
| Adapter | 新增 | 小型 adapter 模块 | Transformer block 内部 |
| Prompt Tuning | 新增 | soft prompt embedding | 输入 embedding 前后 |
| Prefix Tuning | 新增 | 每层 attention 使用的 prefix key/value | Attention |
| LoRA | 新增 | 低秩矩阵 A/B | 通常是 Linear 层 |
| QLoRA | 新增 | LoRA adapter | 量化基础模型上的 Linear 层 |

所以要区分两件事：

```text
部分参数微调：只训练少量参数的大类。
LoRA：部分参数微调的一种，通常把新增参数加在线性层上。
```

因此，并不是所有部分参数微调都要求“新增参数必须加在线性层上”。这个要求主要来自 LoRA 的数学形式。

## 3. LoRA 的核心思想

LoRA 是 Low-Rank Adaptation，低秩适配。

先看普通线性层：

```text
y = W x
```

全量微调会直接更新原始权重：

```text
W
```

LoRA 不直接训练完整的 `W`，而是冻结原始 `W`，额外学习一个低秩增量：

```text
y = W x + ΔW x
```

其中：

```text
ΔW = B A
```

`A` 和 `B` 是两个较小矩阵：

```text
A: r × input_dim
B: output_dim × r
```

`r` 是 LoRA rank，通常远小于原始维度。

所以 LoRA 训练的是：

```text
A 和 B
```

而不是完整的：

```text
W
```

这就是 LoRA 省显存、产物小的主要原因。

## 4. LoRA 训练时哪些参数会更新

使用 LoRA 后，常见状态是：

```text
原模型参数：requires_grad = False
LoRA 参数：requires_grad = True
```

训练时仍然会做：

```text
forward
loss
backward
optimizer.step
```

但 optimizer 只会更新可训练参数，也就是 LoRA adapter 参数。

这意味着：

```text
反向传播仍然会计算梯度路径
但被冻结的原模型参数不会被 optimizer 更新
```

微调产物通常只包含：

```text
adapter_config.json
adapter_model.safetensors
```

而不是完整的基础模型权重。

## 5. PEFT 是什么

PEFT 是 Hugging Face 生态中的 Parameter-Efficient Fine-Tuning 库。

它提供统一接口来做：

```text
LoRA
QLoRA
Adapter
Prompt Tuning
Prefix Tuning
```

常见代码形态：

```python
from peft import LoraConfig, get_peft_model

config = LoraConfig(
    r=8,
    lora_alpha=16,
    lora_dropout=0.05,
    target_modules=["q_proj", "v_proj"],
)

model = get_peft_model(base_model, config)
model.print_trainable_parameters()
```

`get_peft_model` 会把 LoRA adapter 注入到指定模块中，并把可训练参数控制在 adapter 上。

## 6. PEFT 常用 API

PEFT 的 API 可以按训练阶段和推理阶段来理解。

### 6.1 LoraConfig

`LoraConfig` 用来描述 LoRA adapter 怎么创建。

常见字段：

```text
task_type：任务类型，例如 SEQ_CLS、CAUSAL_LM
r：LoRA rank
lora_alpha：LoRA 缩放系数
lora_dropout：LoRA 分支 dropout
target_modules：要注入 LoRA 的模块名
modules_to_save：除了 LoRA 参数外，还要额外保存和训练的模块
```

示例：

```python
from peft import LoraConfig, TaskType

lora_config = LoraConfig(
    task_type=TaskType.SEQ_CLS,
    r=8,
    lora_alpha=16,
    lora_dropout=0.05,
    target_modules=["query", "value"],
)
```

`LoraConfig` 本身不会改变模型，它只是配置对象。

### 6.2 get_peft_model

`get_peft_model(base_model, lora_config)` 会把 LoRA adapter 注入基础模型。

它主要做几件事：

```text
遍历 base_model 模块
找到 target_modules 命中的层
注入 LoRA A/B 参数
冻结大部分基础模型参数
让 LoRA 参数变成可训练
返回 PeftModel
```

示例：

```python
from peft import get_peft_model

model = get_peft_model(base_model, lora_config)
model.print_trainable_parameters()
```

这一步之后，训练流程仍然是普通 PyTorch / Trainer 流程：

```text
forward
loss
backward
optimizer.step
```

变化在于：

```text
optimizer 只能更新 requires_grad=True 的少量 LoRA 参数。
```

### 6.3 print_trainable_parameters

`print_trainable_parameters()` 用来查看当前模型中有多少参数会被训练。

示例输出：

```text
trainable params: 1,837,057
all params: 569,592,834
trainable%: 0.3225
```

它是学习 LoRA 时非常重要的检查点。

如果可训练参数比例仍然很高，说明可能没有正确冻结基础模型，或者 `target_modules` 范围过大。

### 6.4 save_pretrained

PEFT 模型调用：

```python
model.save_pretrained(adapter_path)
```

通常保存的是 adapter，而不是完整基础模型。

核心产物：

```text
adapter_config.json
adapter_model.safetensors
```

`adapter_config.json` 记录：

```text
base_model_name_or_path
peft_type
task_type
target_modules
r
lora_alpha
lora_dropout
```

`adapter_model.safetensors` 保存：

```text
LoRA A/B 参数
modules_to_save 中指定的额外模块参数
```

所以 LoRA adapter 目录通常比完整模型目录小很多。

### 6.5 PeftModel.from_pretrained

推理或继续训练时，需要先加载基础模型，再加载 adapter。

示例：

```python
from peft import PeftModel
from transformers import AutoModelForSequenceClassification

base_model = AutoModelForSequenceClassification.from_pretrained(base_model_path)
model = PeftModel.from_pretrained(base_model, adapter_path)
```

这一步会：

```text
读取 adapter_config.json
确认 adapter 类型和 target_modules
读取 adapter_model.safetensors
把 adapter 权重挂到 base_model 上
```

注意：

```text
adapter_path 不是完整模型。
LoRA adapter 不能脱离 base_model 单独推理。
```

### 6.6 PeftConfig.from_pretrained

`PeftConfig.from_pretrained(adapter_path)` 可以只读取 adapter 配置，不加载模型权重。

常用于：

```text
先从 adapter_config.json 获取 base_model_name_or_path
再加载对应 base model
```

示例：

```python
from peft import PeftConfig

peft_config = PeftConfig.from_pretrained(adapter_path)
base_model_path = peft_config.base_model_name_or_path
```

这个 API 适合在不知道 adapter 对应哪个基础模型时使用。

### 6.7 merge_and_unload

`merge_and_unload()` 会把 LoRA 增量合并回基础模型权重。

示例：

```python
model = PeftModel.from_pretrained(base_model, adapter_path)
merged_model = model.merge_and_unload()
```

合并前：

```text
base model + adapter
```

合并后：

```text
普通 Transformers 模型
```

适合：

```text
部署时不想额外管理 adapter
只使用一个固定 adapter
```

不适合：

```text
需要一个 base model 动态切换多个 adapter
```

### 6.8 load_adapter 和 set_adapter

PEFT 支持一个模型加载多个 adapter。

常见 API：

```python
model.load_adapter(adapter_path, adapter_name="task_a")
model.set_adapter("task_a")
```

用途：

```text
同一个 base model
加载多个任务 adapter
按任务切换当前启用的 adapter
```

例如：

```text
adapter_a：客服语气
adapter_b：工单分类
adapter_c：reranker 排序
```

实际使用时要注意：

```text
不同 adapter 通常应对应兼容的 base model 和任务结构。
```

### 6.9 TaskType

`TaskType` 用来告诉 PEFT 当前 adapter 面向什么模型任务。

常见值：

| TaskType | 场景 |
|---|---|
| `SEQ_CLS` | 序列分类、文本对打分、reranker |
| `TOKEN_CLS` | token 分类，例如 NER |
| `CAUSAL_LM` | 自回归生成模型，例如 GPT / LLaMA |
| `SEQ_2_SEQ_LM` | encoder-decoder 生成模型，例如 T5 |

它不决定 loss。

例如当前 reranker 中：

```python
task_type=TaskType.SEQ_CLS
```

表示模型结构是 sequence classification 类。

但训练 loss 仍然由我们自定义：

```text
-logsigmoid(positive_score - negative_score)
```

## 7. LoRA 常见配置项

| 参数 | 含义 |
|---|---|
| `r` | LoRA rank，控制低秩矩阵大小 |
| `lora_alpha` | LoRA 缩放系数，影响增量权重强度 |
| `lora_dropout` | LoRA 分支上的 dropout，降低过拟合 |
| `target_modules` | 要注入 LoRA 的模块名 |
| `bias` | 是否训练 bias |
| `task_type` | 任务类型，用于部分模型适配 |

### 7.1 r

`r` 越大：

```text
可训练参数越多
表达能力越强
显存和存储成本越高
```

`r` 越小：

```text
更省资源
但适配能力可能不足
```

### 7.2 target_modules

`target_modules` 决定 LoRA 插到哪些模块上。对标准 LoRA 来说，目标通常是线性层。

原因是 LoRA 的核心公式就是在线性变换上增加低秩增量：

```text
原始线性层：y = W x
LoRA 后：  y = W x + B A x
```

被命中的线性层会保留原始 `W`，同时新增可训练的 `A/B` 参数：

```text
W：冻结
A/B：训练
```

所以 `target_modules` 本质上是在回答：

```text
我希望模型的哪些计算位置具备可学习的任务适配能力？
```

#### 7.2.1 Transformer 里常见可注入位置

LLM 中常见目标：

```text
q_proj
k_proj
v_proj
o_proj
gate_proj
up_proj
down_proj
```

BERT / RoBERTa / XLM-R 这类 encoder 模型中，模块名可能是：

```text
query
key
value
dense
```

这些名字不是固定标准，具体要看模型结构，不能死记。

可以通过打印模型模块名确认：

```python
for name, module in model.named_modules():
    print(name)
```

只看线性层可以这样打印：

```python
import torch

for name, module in model.named_modules():
    if isinstance(module, torch.nn.Linear):
        print(name)
```

#### 7.2.2 attention 的 query / key / value 是什么

Transformer block 里通常包含 attention 和 MLP / FFN。

Attention 层用于让 token 之间互相交换信息。每个 token 会被线性层映射成三类向量：

```text
Query：我想找什么信息
Key：我有什么信息特征
Value：如果别人关注我，我提供什么内容
```

对应的线性层常见名字是：

```text
q_proj / query
k_proj / key
v_proj / value
```

还有一个输出投影：

```text
o_proj / dense
```

它负责把 attention 计算后的结果再映射回 hidden size。

#### 7.2.3 为什么常先选 query / value

很多 LoRA 实验会先从：

```text
q_proj, v_proj
```

或 BERT 类模型中的：

```text
query, value
```

开始。

直觉上：

```text
query 影响 token 想关注什么
value 影响 token 被关注后提供什么内容
```

这两个位置能以较少参数影响 attention 行为，因此是常见低成本起点。

如果效果不够，再扩大范围：

```text
query, key, value
query, key, value, dense
attention + MLP / FFN 线性层
```

范围越大：

```text
可训练参数越多
适配能力可能越强
显存、训练时间和过拟合风险也越高
```

#### 7.2.4 选择 target_modules 靠什么

初始选择通常靠：

```text
模型结构
任务经验
资源预算
常见实践
```

最终选择应该靠实验验证。

可以做对照实验：

```text
方案 A：query, value
方案 B：query, key, value
方案 C：query, key, value, dense
方案 D：attention + MLP / FFN 线性层
```

比较：

```text
可训练参数数量
训练速度
adapter 大小
eval 指标
完整 RAG 离线指标
是否过拟合
```

所以 `target_modules` 不是随便填，也不是只能靠玄学。更准确的说法是：

```text
先用经验选择合理起点，再用实验指标决定是否扩大或收缩。
```

## 8. QLoRA 原理与流程

QLoRA 可以理解为：

```text
4bit 量化加载基础模型 + LoRA adapter 微调
```

它不是新的任务，也不是新的 loss。

普通 LoRA 和 QLoRA 的训练目标可以完全一样：

```text
分类 loss
pairwise ranking loss
SFT token-level loss
DPO loss
```

区别主要在基础模型的加载方式。

### 8.1 LoRA 和 QLoRA 的核心区别

LoRA：

```text
基础模型通常用 fp16 / bf16 / fp32 加载
冻结基础模型
训练 LoRA adapter
```

QLoRA：

```text
基础模型用 4bit 量化加载
冻结量化后的基础模型
训练 LoRA adapter
```

所以 QLoRA 主要解决：

```text
大模型显存不够的问题
```

它改变的是：

```text
base model 的存储和加载精度
```

通常不改变：

```text
数据格式
训练任务
loss 设计
adapter 保存方式
```

### 8.2 什么是量化

模型参数默认可能是：

```text
fp32：32 bit 浮点数
fp16：16 bit 浮点数
bf16：16 bit brain floating point
```

量化是把权重用更低 bit 表示，例如：

```text
int8
int4
```

直觉上：

```text
bit 数越低，显存占用越小
但表示精度也越低
```

QLoRA 中常见的是 4bit 量化。

需要注意：

```text
4bit 主要用于存储基础模型权重。
训练时 LoRA adapter 通常仍然用 fp16 / bf16 等精度更新。
```

也就是说，QLoRA 不是“所有东西都 4bit 训练”。

### 8.3 NF4 和 double quantization

QLoRA 论文中常见两个概念：

```text
NF4
double quantization
```

NF4 是 NormalFloat 4-bit，是一种更适合神经网络权重分布的 4bit 表示方式。

可以粗略理解为：

```text
不是简单均匀地把数值切成 16 档
而是针对模型权重常见分布设计 4bit 表示
```

double quantization 是进一步压缩量化常量，减少额外存储开销。

学习阶段先记住：

```text
NF4：更适合模型权重的 4bit 数据类型
double quantization：进一步降低量化相关开销
```

不用一开始深挖数学细节。

### 8.4 QLoRA 常见 API 流程

典型 QLoRA 流程是：

```text
1. 创建 BitsAndBytesConfig
2. 用 quantization_config 量化加载 base model
3. 调用 prepare_model_for_kbit_training
4. 创建 LoraConfig
5. get_peft_model 注入 LoRA adapter
6. 使用 Trainer / 自定义训练循环训练 adapter
7. 保存 adapter
```

概念代码：

```python
from transformers import AutoModelForCausalLM, BitsAndBytesConfig
from peft import LoraConfig, get_peft_model, prepare_model_for_kbit_training

bnb_config = BitsAndBytesConfig(
    load_in_4bit=True,
    bnb_4bit_quant_type="nf4",
    bnb_4bit_compute_dtype=torch.bfloat16,
    bnb_4bit_use_double_quant=True,
)

base_model = AutoModelForCausalLM.from_pretrained(
    base_model_path,
    quantization_config=bnb_config,
    device_map="auto",
)

base_model = prepare_model_for_kbit_training(base_model)

lora_config = LoraConfig(
    r=8,
    lora_alpha=16,
    lora_dropout=0.05,
    target_modules=["q_proj", "v_proj"],
)

model = get_peft_model(base_model, lora_config)
```

这里的重点是：

```text
BitsAndBytesConfig 负责量化加载 base model。
prepare_model_for_kbit_training 做 k-bit 训练前的准备。
LoraConfig / get_peft_model 仍然负责 LoRA adapter。
```

### 8.5 普通 LoRA vs QLoRA 的代码级对照

普通 LoRA 的核心代码通常是：

```python
from transformers import AutoModelForSequenceClassification
from peft import LoraConfig, get_peft_model

base_model = AutoModelForSequenceClassification.from_pretrained(
    base_model_path,
)

lora_config = LoraConfig(
    r=8,
    lora_alpha=16,
    lora_dropout=0.05,
    target_modules=["query", "value"],
    task_type="SEQ_CLS",
)

model = get_peft_model(base_model, lora_config)
```

这段代码做了三件事：

```text
1. 正常精度加载 base model
2. 定义 LoRA adapter 应该插入哪些层
3. 用 get_peft_model 包装模型，让训练只更新 adapter 参数
```

QLoRA 的核心代码通常是：

```python
import torch
from transformers import AutoModelForSequenceClassification, BitsAndBytesConfig
from peft import LoraConfig, get_peft_model, prepare_model_for_kbit_training

bnb_config = BitsAndBytesConfig(
    load_in_4bit=True,
    bnb_4bit_quant_type="nf4",
    bnb_4bit_compute_dtype=torch.bfloat16,
    bnb_4bit_use_double_quant=True,
)

base_model = AutoModelForSequenceClassification.from_pretrained(
    base_model_path,
    quantization_config=bnb_config,
    device_map="auto",
)

base_model = prepare_model_for_kbit_training(base_model)

lora_config = LoraConfig(
    r=8,
    lora_alpha=16,
    lora_dropout=0.05,
    target_modules=["query", "value"],
    task_type="SEQ_CLS",
)

model = get_peft_model(base_model, lora_config)
```

相比普通 LoRA，QLoRA 多出来的关键点是：

```text
BitsAndBytesConfig：声明 4bit 量化方式。
quantization_config：让 from_pretrained 以量化方式加载基础模型。
device_map="auto"：让 Transformers / Accelerate 自动放置模型设备。
prepare_model_for_kbit_training：对低 bit 模型做训练前准备。
```

两者相同的部分是：

```text
数据格式可以相同
loss 可以相同
Trainer / 自定义训练循环可以大体相同
保存的 adapter 结构可以相同
```

两者不同的部分是：

```text
普通 LoRA：base model 用 fp16 / bf16 / fp32 加载。
QLoRA：base model 用 4bit 加载。
```

因此可以把它们的关系理解成：

```text
LoRA 决定“训练哪些新增参数”
QLoRA 决定“基础模型以更低显存方式加载”
```

QLoRA 常见报错也多发生在加载阶段，而不是 loss 或数据阶段：

```text
bitsandbytes 不兼容
CUDA 版本不匹配
Windows 环境支持不完整
GPU 不支持某些低 bit kernel
device_map / accelerate 配置问题
```

所以学习时可以先读懂 API 流程，不必马上在当前环境中强行跑通。

### 8.6 prepare_model_for_kbit_training 做什么

`prepare_model_for_kbit_training` 是 PEFT 提供的辅助函数。

它通常会做一些 k-bit 训练前的模型处理，例如：

```text
确保部分层用合适精度计算
处理 LayerNorm / 输入梯度等训练稳定性细节
为低 bit 基础模型 + LoRA 训练做准备
```

不用把它理解成新的训练算法。

它更像：

```text
让量化加载的 base model 更适合接 LoRA 训练的工程准备步骤。
```

### 8.7 QLoRA 的优缺点

优点：

- 显著降低大模型微调显存。
- 仍然只保存 adapter，产物小。
- 适合单卡或较小显存训练更大的 LLM。

缺点：

- 依赖 `bitsandbytes` 等量化库。
- 对 GPU、CUDA、Windows 环境兼容性要求更高。
- 排错成本高于普通 LoRA。
- 推理和训练速度不一定总是更快，取决于硬件和内核支持。

### 8.8 是否适合当前 reranker

QLoRA 最常见于大语言模型微调。

当前 reranker 虽然也有数亿参数，但我们已经能用普通 LoRA 跑通：

```text
trainable%: 0.3225
adapter_model.safetensors 约 7.36MB
```

因此学习顺序上建议：

```text
先掌握普通 LoRA
再理解 QLoRA 概念
最后根据显存压力决定是否实战 QLoRA
```

不建议为了“用上 QLoRA”而强行改当前 reranker 链路。

## 9. Adapter 怎么用于推理

LoRA 微调后，通常有两种推理方式。

### 9.1 base model + adapter 动态加载

先加载基础模型：

```python
base_model = AutoModelForSequenceClassification.from_pretrained(base_model_path)
```

再加载 adapter：

```python
from peft import PeftModel

model = PeftModel.from_pretrained(base_model, adapter_path)
```

这种方式适合：

```text
一个 base model 搭配多个任务 adapter
按场景切换 adapter
```

### 9.2 merge adapter

也可以把 LoRA adapter 合并回基础模型：

```python
model = model.merge_and_unload()
```

合并后更像一个普通模型。

适合：

```text
部署时不想额外管理 adapter
只保留一个最终模型目录
```

但合并后灵活性会降低。

## 10. LoRA 和当前 reranker 微调的关系

当前 reranker 全量微调更新的是：

```text
base reranker 的全部可训练参数
```

保存的是：

```text
完整模型权重
```

如果改成 LoRA：

```text
冻结 base reranker
只训练 LoRA adapter 参数
```

保存的是：

```text
adapter 权重
```

训练目标仍然可以不变：

```text
loss = -logsigmoid(positive_score - negative_score)
```

变化的是：

```text
参数更新方式
```

不是：

```text
任务、数据格式或 loss 必须改变
```

这点很重要：

```text
LoRA 是参数更新方式，不是训练任务。
```

## 11. 什么场景适合 LoRA

LoRA 适合：

- 模型较大，全量微调成本高。
- 想为多个任务保存多个小 adapter。
- 数据量不大，想降低过拟合风险。
- 需要快速实验多个版本。
- 希望基础模型保持稳定，只做任务适配。

LoRA 不一定适合：

- 模型很小，全量微调成本已经很低。
- 任务和基础模型差异极大，需要更强适配能力。
- 需要修改 embedding 层、输出 head 或大量非线性模块。
- 对推理部署链路不想引入 adapter 管理。

## 12. 学习顺序建议

建议按这个顺序学习：

```text
1. 先理解全量微调：所有参数都可能更新。
2. 再理解冻结层：只训练 head 或部分层。
3. 再理解 LoRA：冻结原模型，只训练低秩增量。
4. 再理解 PEFT：用统一库注入和保存 adapter。
5. 最后理解 QLoRA：量化基础模型后做 LoRA。
```

对应代码实验建议：

```text
先在当前 reranker Trainer 版中接入 LoRA。
再观察 trainable parameters 数量变化。
再比较完整模型输出和 adapter 输出体积。
最后再考虑 embedding 模型或 LLM 的 LoRA / QLoRA。
```

## 13. 当前 reranker 的 LoRA 实验记录

当前已新增 LoRA 版训练脚本：

```text
ai-service/fine_tuning/train_reranker_lora.py
ai-service/fine_tuning/smoke_load_lora_reranker.py
```

它复用 Trainer 版的：

```text
PairwiseRerankerDataset
PairwiseDataCollator
PairwiseRerankerTrainer
compute_metrics
```

变化点只在模型加载阶段：

```text
加载 base reranker
创建 LoraConfig
调用 get_peft_model 注入 LoRA adapter
训练时只更新 LoRA 参数和 PEFT 保留的分类相关模块
```

当前 `bge-reranker-v2-m3` 打印出的线性层是 RoBERTa 风格：

```text
roberta.encoder.layer.0.attention.self.query
roberta.encoder.layer.0.attention.self.key
roberta.encoder.layer.0.attention.self.value
roberta.encoder.layer.0.attention.output.dense
roberta.encoder.layer.0.intermediate.dense
roberta.encoder.layer.0.output.dense
...
classifier.dense
classifier.out_proj
```

因此第一版 LoRA 配置选择：

```text
target_modules = query value
r = 8
lora_alpha = 16
lora_dropout = 0.05
```

选择 `query/value` 的原因：

```text
query 影响 token 想关注什么
value 影响 token 被关注后提供什么内容
这两个位置是 attention LoRA 的常见低成本起点
```

烟测结果：

```text
trainable params: 1,837,057
all params: 569,592,834
trainable%: 0.3225
eval_pairwiseAccuracy: 0.8667
eval_averageMargin: 3.5116
```

保存 adapter 后，核心产物是：

```text
adapter_config.json
adapter_model.safetensors
```

其中 `adapter_model.safetensors` 约 7.36MB，明显小于完整模型权重。

这说明 LoRA 改变的是：

```text
参数更新方式和保存产物
```

而不是：

```text
训练数据格式
pairwise loss
Trainer 训练生命周期
```

### 13.1 Adapter 加载与推理验证

LoRA adapter 不是完整模型，不能脱离 base model 单独推理。

验证脚本：

```text
ai-service/fine_tuning/smoke_load_lora_reranker.py
```

基础加载流程：

```python
base_model = AutoModelForSequenceClassification.from_pretrained(base_model_path)
model = PeftModel.from_pretrained(base_model, adapter_path)
```

这一步会读取：

```text
adapter_config.json
adapter_model.safetensors
```

并把 adapter 权重挂到 base model 对应的 `target_modules` 上。

烟测命令：

```powershell
cd ai-service
python fine_tuning\smoke_load_lora_reranker.py --adapter-path fine_tuning\outputs\smoke-test-lora-reranker-save
```

输出会包含：

```text
adapterConfig：peft_type、task_type、target_modules、r、lora_alpha 等
scores.base：原始 base model 打分
scores.basePlusAdapter：base model + adapter 打分
```

也可以验证 merge：

```powershell
cd ai-service
python fine_tuning\smoke_load_lora_reranker.py --adapter-path fine_tuning\outputs\smoke-test-lora-reranker-save --merge-and-score --no-compare-base
```

`merge_and_unload()` 会把 LoRA 增量合并回 base model，返回普通 Transformers 模型。

两种推理方式区别：

| 方式 | 特点 |
|---|---|
| base model + adapter | 灵活，一个 base model 可以切换多个 adapter |
| merge_and_unload | 部署更像普通模型，但失去动态切换 adapter 的灵活性 |

当前 1 step adapter 上，base 和 adapter 分数可能相同或非常接近，这是正常的。它的学习意义主要是验证：

```text
adapter 可以加载
adapter_config 能描述 base model 和 target_modules
base + adapter 能输出同结构 logits / score
merge 后仍能推理
```

## 14. 一句话总结

全量微调改变整个模型。

LoRA 冻结原模型，只训练很小的低秩增量。

PEFT 是把 LoRA 这类参数高效微调方式工程化的库。

QLoRA 是为了更省显存，把基础模型量化后再训练 LoRA adapter。
