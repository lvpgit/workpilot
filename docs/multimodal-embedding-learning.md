# 多模态 Embedding 学习文档

## 1. 文档目的

本文档用于记录多模态 embedding 和多模态检索的通用知识，重点讲清楚：

```text
什么是多模态 embedding
为什么普通 text embedding 不能直接检索图片
image-text embedding、multivector、visual late interaction 分别是什么
Unified VLM Backbones 和检索架构之间是什么关系
复杂文档、表格、图片、视频在不同方案下怎么建索引和检索
```

本文是通用学习文档，不绑定具体项目实现。项目进度、接口、表结构和落地计划应记录在项目文档中。

## 2. 从文本 Embedding 到多模态 Embedding

文本 embedding 的输入是文本，输出是向量：

```text
"怎么申请系统权限"
-> text embedding model
-> [0.12, -0.03, 0.88, ...]
```

它适合做：

```text
文本语义检索
相似问题匹配
RAG chunk 召回
推荐、聚类、去重
```

多模态 embedding 则希望把不同模态也编码成可比较的向量：

```text
文本 -> text encoder -> text vector
图片 -> image encoder -> image vector
音频 -> audio encoder -> audio vector
视频帧 -> vision encoder -> frame vector
```

关键点不只是“每种模态都能变成向量”，而是这些向量是否处在同一个或可对齐的语义空间里。

如果文本向量和图片向量没有对齐，那么：

```text
文本 query 向量 vs 图片向量
```

即使都能计算余弦相似度，分数也没有稳定语义。

多模态 embedding 真正重要的是：

```text
一段文本描述和对应图片的向量应该接近；
无关文本和图片的向量应该远离。
```

## 3. 多模态 Embedding 的核心：跨模态对齐

以图文检索为例，模型训练时通常会使用图片和文本配对数据：

```text
图片：一张红色学生证封面
文本："红色学生证封面"

图片：一张系统错误弹窗截图
文本："Windows 应用启动失败的错误提示"
```

训练目标是让匹配的图文更近，不匹配的图文更远。

一个简化的对比学习思路是：

```text
batch = [
  (image_1, text_1),
  (image_2, text_2),
  (image_3, text_3)
]

image_vectors = image_encoder(images)
text_vectors = text_encoder(texts)

similarity_matrix = image_vectors @ text_vectors.T

目标：
similarity(image_i, text_i) 高
similarity(image_i, text_j) 低，i != j
```

这样训练后，就可以支持：

```text
文搜图：用文本查询图片
图搜图：用图片查询相似图片
图搜文：用图片查询相关文本
图文混合召回：文本片段、图片、视频帧一起参与召回
```

CLIP 类模型就是经典图文对齐模型。它通常包含两个编码器：

```text
image encoder：把图片编码为向量
text encoder：把文本编码为向量
```

两个编码器输出到同一个向量空间，后续用相似度进行匹配。

### 3.1 模型如何区分文本和图片输入

CLIP 类模型通常既能编码文本，也能编码图片，但不是把所有输入都当成同一种数据处理。

更准确地说，它通常有两个入口：

```text
文本输入 -> text encoder -> text embedding
图片输入 -> image encoder -> image embedding
```

工程调用时一般通过 API 或输入类型区分。例如：

```python
model.encode_text(["红色学生证封面"])
model.encode_image([image])
```

或者某些封装会用同一个 `encode` 方法，但根据输入对象类型走不同编码逻辑：

```python
model.encode(["红色学生证封面"])
model.encode([PIL.Image.open("student-card.jpg")])
```

因此，图文 embedding 不是：

```text
图片路径字符串 -> text encoder
```

也不是：

```text
文字截图 -> image encoder 后自动等价于文本语义
```

而是：

```text
文本 query 用 text encoder；
图片内容用 image encoder；
两者输出到可比较的图文对齐空间。
```

这也是文搜图能成立的基础：

```text
用户问题："找红色学生证封面"
-> text encoder
-> text vector

历史图片：student-card.jpg
-> image encoder
-> image vector

text vector 和 image vector 相似
-> 图片被召回
```

## 4. Vision Summary 和 Image Embedding 的区别

Vision summary 是“先看图，再写成文字”：

```text
图片
-> Vision LLM
-> "这是一张学生证封面，红色皮革背景，上方有学校名称。"
-> text embedding
-> 文本检索
```

Image embedding 是“直接把图片编码成向量”：

```text
图片
-> image-text embedding model
-> image vector
-> 图片向量检索 / 图文向量检索
```

二者不是替代关系，而是互补关系。

| 方案 | 入库内容 | 检索方式 | 优点 | 局限 |
|---|---|---|---|---|
| OCR | 图片中的文字 | 关键词 / 文本向量 | 适合截图、票据、扫描件文字检索 | 不理解整体视觉语义 |
| Vision summary | 图片描述文本 | 文本向量 / BM25 | 可解释、可审计、复用文本 RAG | 摘要可能丢失细节 |
| Image embedding | 图片向量 | 图文向量 / 图搜图 | 能召回视觉相似内容 | 需要多模态模型和向量索引 |
| 混合方案 | OCR + summary + image vector | 多路召回融合 | 覆盖最稳 | 工程复杂度更高 |

企业里常见演进顺序是：

```text
先做 OCR / ASR / 文档解析
-> 再做 Vision summary
-> 再补 image embedding
-> 最后做多路召回、视觉 rerank 和复杂文档检索
```

### 4.1 有了图文 Embedding，还需要文本 Embedding 吗

通常仍然需要。

CLIP 类图文 embedding 模型虽然也能编码文本，但它的文本编码器主要目标是“和图片对齐”。专业文本 embedding 模型的目标则是“让文本和文本之间的语义关系更适合检索”。

二者优化方向不同：

| 模型类型 | 主要目标 | 更适合 |
|---|---|---|
| 专业文本 embedding | 文本和文本语义匹配 | 文档 chunk、知识库文本、RAG 问答 |
| 图文 embedding | 文本和图片语义对齐 | 文搜图、图搜图、图片/页面图/视频帧召回 |

例如：

```text
问题：员工如何申请权限？
```

这类问题通常应该用文本 embedding 检索制度文档 chunk。

```text
问题：找一下之前那个红色封面的学生证图片
```

这类问题应该用图文 embedding 的 text encoder 去检索 image vectors。

所以更稳的系统不是用图文 embedding 替换所有文本 embedding，而是保留两套各自擅长的索引：

```text
文本知识库：
文档 chunk -> text embedding -> 文本向量索引

多模态图片库：
图片 / PDF 页面图 / 视频关键帧 -> image embedding -> 图片向量索引

查询阶段：
普通知识问题 -> 文本 embedding 检索文本
找图片/截图/图表/页面 -> 图文 embedding 检索图片
混合问题 -> 两边都查，再融合
```

一句话：

```text
图文 embedding 补的是“文本和图片能互相检索”的能力，
不是替代专业文本 embedding。
```

## 5. 常见模型和架构方案

### 5.1 CLIP 类双塔模型

CLIP 类模型通常是双塔结构：

```text
图片塔：image encoder
文本塔：text encoder

图片 -> image vector
文本 -> text vector
```

查询时可以这样做：

```text
用户问题："找一张学生证封面图片"
-> text encoder
-> query vector
-> 到图片向量库检索相近 image vectors
```

优点：

```text
结构清晰
检索速度快
适合大规模向量库
支持文搜图和图搜图
```

局限：

```text
通常是单向量表示，细粒度能力有限
复杂表格、局部文字、版面关系可能不够好
中文效果取决于模型训练数据
```

适合场景：

```text
图片库检索
截图相似检索
商品图、设备图、图标、海报检索
视频关键帧粗召回
```

#### 5.1.1 jina-clip-v2 的定位

`jina-clip-v2` 可以理解为 CLIP 类图文 embedding 模型。

它不是原始 OpenAI CLIP，而是沿着 CLIP 的图文对齐思路做了多语言和工程能力增强：

```text
文本 -> text encoder -> text embedding
图片 -> image encoder -> image embedding
```

它适合：

```text
文搜图
图搜图
图搜文
图片相似度计算
图片零样本分类
```

它不等于：

```text
通用聊天 VLM
复杂文档 late interaction 模型
专业文本 RAG embedding 的完全替代品
```

在第一版多模态向量检索中，这类模型常用于：

```text
入库阶段：
图片 / PDF 页面图 / 视频关键帧
-> image encoder
-> image vector

查询阶段：
用户文本问题
-> text encoder
-> query vector

检索阶段：
query vector vs image vectors
-> 返回相关图片、页面图或关键帧
```

### 5.2 SigLIP 类改进

SigLIP 和 CLIP 方向相近，仍然是图文对齐模型，但训练目标从传统 softmax 对比损失改为 sigmoid loss 思路。

可以先把它理解成：

```text
仍然是 image encoder + text encoder；
仍然用于图文相似度；
改进点主要在训练目标和大规模训练稳定性上。
```

在工程选型时，CLIP、OpenCLIP、SigLIP、BGE-VL、E5-V 等都可以归到“图文对齐 embedding / retriever”大类里比较。

选型时重点看：

```text
是否支持中文
输出维度
推理速度
是否能本地部署
是否支持批量编码
模型许可证
在目标数据上的召回效果
```

### 5.3 Unified VLM Backbones

Unified VLM Backbones 指统一的视觉语言模型骨干架构。它关注的是模型如何把图片、视频、文本等信息统一编码、对齐和推理。

这类模型通常会做：

```text
图片 -> patch / visual token
视频 -> frame token / temporal token
文本 -> text token
多模态 token 对齐到统一模型上下文
LLM / decoder 进行理解和生成
```

它解决的是“模型理解能力”问题，例如：

```text
看图问答
图表理解
复杂截图理解
文档页面理解
视频片段理解
视觉推理
```

Unified VLM Backbone 不等于完整 RAG 系统。

它更像是多模态系统中的理解核心：

```text
图片 / 页面图 / 视频帧
-> Unified VLM
-> 回答、摘要、结构化提取、视觉推理结果
```

如果要做知识库检索，还需要：

```text
索引结构
向量库
metadata filter
召回融合
rerank
权限控制
引用和溯源
```

适合使用 Unified VLM 的位置：

```text
生成 Vision summary
对检索出来的图片做二次理解
复杂图表问答
PDF 页面视觉解析
视频关键帧理解
视觉证据压缩成文本或结构化数据
```

### 5.4 单向量 Image Embedding

单向量 image embedding 是最常见、最容易落地的图片检索方案。

它把一张图片编码为一个向量：

```text
image.png -> [0.31, -0.22, ...]
```

向量库中每个图片对象通常对应一个 point：

```json
{
  "id": "image-001",
  "vector": [0.31, -0.22, 0.08],
  "payload": {
    "fileName": "error.png",
    "modality": "image",
    "objectKey": "attachments/error.png",
    "visionSummary": "截图显示系统登录失败。",
    "source": "chat_attachment"
  }
}
```

用户查询时：

```text
文本 query -> text encoder -> query vector
向量库搜索 -> 返回相似图片
```

优点：

```text
实现简单
向量数量少
查询速度快
适合第一版多模态向量检索
```

缺点：

```text
一张复杂图片被压缩成一个向量，细节会损失
复杂文档页面、表格、长截图的局部匹配能力有限
```

### 5.5 Multivector

Multivector 指一个对象不只存一个向量，而是存多个向量。

例如一个文档页面可以被表示为多个视觉 patch 向量：

```text
PDF page 1
-> [
     vector_patch_1,
     vector_patch_2,
     vector_patch_3,
     ...
   ]
```

一个查询也可以被表示为多个 token 向量：

```text
"这张发票里的金额是多少"
-> [
     vector_token_1,
     vector_token_2,
     ...
   ]
```

匹配时不是简单算两个整体向量的相似度，而是做更细粒度的匹配。

multivector 的优势是：

```text
保留局部信息
适合长文档、复杂页面、图表、表格
比单向量更容易命中局部相关区域
```

代价是：

```text
向量数量显著增加
存储成本更高
检索计算更重
工程调试更复杂
```

### 5.6 Visual Late Interaction

Visual Late Interaction 可以理解成“视觉版细粒度检索”。

普通单向量检索：

```text
一页 PDF -> 一个 page vector
一个 query -> 一个 query vector
cosine(page_vector, query_vector)
```

Visual Late Interaction：

```text
一页 PDF -> 多个视觉 patch vectors
一个 query -> 多个文本 token vectors
对 token 和 patch 做细粒度匹配
最后聚合成页面相关性分数
```

一个简化的 MaxSim 思路：

```text
score(query, page) = sum(
  for each query_token_vector:
    max similarity(query_token_vector, all_page_patch_vectors)
)
```

也就是说，查询中的每个语义点都可以在页面的多个视觉区域里找最匹配的部分。

这类方案代表是 ColPali / ColQwen 方向：

```text
PDF 页面直接作为图片输入视觉语言模型
输出页面级多向量表示
查询文本输出多向量表示
用 late interaction 做检索
```

它很适合：

```text
复杂 PDF
扫描文档
表格和图表很多的文档
版式重要的文档
传统 OCR 容易破坏阅读顺序的材料
```

它不一定适合第一版全部场景，因为成本更高：

```text
每页多个向量，存储量大
检索计算重
需要向量库支持 multivector
索引和更新复杂
```

### 5.7 ColPali / ColQwen 类视觉文档检索

ColPali 这类方案的核心思想是：

```text
不要先把 PDF 页面强行 OCR 成文本；
直接把页面截图输入 VLM；
生成页面的视觉多向量表示；
用 late interaction 检索相关页面。
```

它特别适合“文档页面本身就是视觉对象”的场景：

```text
图表型报告
扫描 PDF
手册截图
排版复杂合同
图文混排制度文档
表格密集材料
```

与传统文本 RAG 对比：

| 维度 | 文本 RAG | ColPali 类视觉检索 |
|---|---|---|
| 输入 | 解析后的文本 chunk | 页面图片 |
| 索引单位 | 文本段落 / chunk | PDF 页 / 页面 patch |
| 依赖 OCR | 通常依赖 | 不强依赖 OCR |
| 版式信息 | 容易丢 | 保留较多 |
| 存储成本 | 较低 | 较高 |
| 适合第一版 | 是 | 视场景而定 |

更稳的企业做法通常不是完全替代，而是组合：

```text
可解析文本 -> 文本 RAG
扫描页 / 复杂页 -> 视觉文档检索
表格 -> 结构化表格索引
页面图 -> Vision summary + image embedding
```

## 6. 不同场景下怎么选方案

### 6.1 普通图片、截图、产品图

推荐：

```text
OCR，可选
Vision summary
single-vector image embedding
```

适合问题：

```text
找一张包含登录错误的截图
找相似设备照片
找红色封面的证件图片
这张图大概是什么内容
```

第一版通常不需要 Visual Late Interaction。

### 6.2 扫描件和文字图片

推荐：

```text
OCR
Vision summary
image embedding 作为补充
```

如果扫描件版式复杂、OCR 质量差，再考虑：

```text
页面级视觉文档检索
Visual Late Interaction
```

### 6.3 复杂 PDF

推荐分层：

```text
可解析文本页 -> 文本 chunk + dense/sparse 检索
低文本扫描页 -> OCR + Vision summary
图文混合页 -> 文本索引 + 页面图索引
复杂表格/图表页 -> 视觉文档检索或专门表格解析
```

如果业务中大量 PDF 都是复杂版式，ColPali / ColQwen 类方案价值很高。

如果大多数 PDF 是普通文本文件，先做文本 RAG 更划算。

### 6.4 表格

表格不要只靠 image embedding。

表格最重要的是结构：

```text
行
列
表头
单元格
数值类型
单位
筛选条件
聚合关系
```

推荐：

```text
结构化解析为 CSV / JSON / Markdown table
表格标题和说明进入文本索引
关键字段进入结构化索引
必要时页面图进入视觉检索
```

用户问精确问题时：

```text
“2025 年 Q4 销售额是多少”
```

结构化查询通常比纯向量检索更可靠。

用户问语义问题时：

```text
“哪个部门增长最快”
```

可以结合结构化计算和 LLM 解释。

### 6.5 视频

视频通常拆成：

```text
音频 -> ASR transcript
关键帧 -> Vision summary
关键帧 -> image embedding
时间戳 -> metadata
```

检索时可以支持：

```text
文本检索 transcript
文本检索 frame summary
文搜图检索关键帧
按时间戳定位原视频
```

如果需要理解动作连续性，单帧检索不够，还要考虑：

```text
短片段级视频 embedding
动作识别模型
视频原生理解模型
事件时间轴建模
```

## 7. 索引设计：多路索引比单一路线更现实

一个较完整的多模态知识库通常不是只有一个向量库。

更常见的是多路索引：

```text
文本索引：
  parsed text
  OCR text
  ASR transcript
  Vision summary
  table markdown

稠密文本向量：
  text embedding

稀疏文本向量：
  BM25 / sparse vector

图片向量：
  image embedding
  page image embedding
  video frame embedding

多向量索引：
  document page multivectors
  visual patch vectors

结构化索引：
  documentId
  pageNumber
  sheetName
  rowIndex
  timestampSeconds
  objectKey
  permission fields
```

检索流程可以是：

```text
用户问题
-> 判断意图和模态
-> 文本 hybrid search
-> 图片向量检索
-> 视觉文档检索，可选
-> metadata filter
-> 去重
-> RRF / score normalization / rerank
-> LLM 基于证据回答
```

注意：不同检索通道的分数不能直接比较。

例如：

```text
BM25 score
dense vector cosine score
image embedding cosine score
late interaction score
reranker score
```

这些分数分布不同，通常需要：

```text
RRF 融合
归一化
分通道 topK
规则加权
reranker 重新排序
```

## 8. 多模态 Rerank

多模态检索也需要 rerank。

粗召回可能返回：

```text
文本 chunk
图片
PDF 页面图
视频关键帧
表格片段
```

rerank 可以分几类：

| 类型 | 输入 | 适合场景 |
|---|---|---|
| 文本 reranker | query + 文本片段 | 文本 RAG |
| 图文 reranker | query + 图片 | 文搜图后精排 |
| VLM 判断 | query + 图片/页面 + 文本说明 | 复杂视觉证据判断 |
| 规则 rerank | metadata、时间、来源、权限、业务优先级 | 工程兜底 |

第一版可以先用简单融合：

```text
文本召回 topK
图片召回 topK
summary 召回 topK
合并去重
按来源和分数做轻量排序
```

后续再引入更贵的 VLM rerank。

## 9. 工程落地顺序建议

不要一开始就上最复杂方案。

比较稳的学习和落地顺序是：

```text
1. 文本 RAG
   parsed text / OCR / ASR / Vision summary -> text embedding

2. 单向量图文检索
   image-text embedding -> image vector collection

3. 多路召回融合
   text hybrid search + image search + metadata filter

4. 视觉 rerank
   用 VLM 对候选图片、页面图做二次判断

5. 复杂文档视觉检索
   ColPali / ColQwen / Visual Late Interaction

6. 优化成本
   向量压缩、patch 裁剪、缓存、异步索引、按需重建
```

这个顺序的好处是：

```text
每一阶段都能产生可用能力
不会一次性改动所有索引结构
更容易定位效果问题
可以按真实业务数据决定是否需要重方案
```

## 10. 常见误区

### 10.1 “有了多模态 LLM，就不需要 embedding”

不对。

多模态 LLM 负责理解和生成，embedding 负责大规模检索。

如果资料很多，不能每次都把所有图片、PDF、视频都塞给 LLM。仍然需要：

```text
索引
召回
过滤
排序
引用
权限控制
```

### 10.2 “Vision summary 等于 image embedding”

不对。

Vision summary 是文本化代理，image embedding 是视觉向量。

summary 更适合审计和文本检索；image embedding 更适合图文检索和图搜图。

### 10.3 “所有图片都应该进入多模态向量库”

不一定。

企业系统要考虑：

```text
权限
隐私
存储成本
是否有长期检索价值
是否只是一次性聊天附件
是否需要用户确认入库
```

### 10.4 “Visual Late Interaction 一定比普通 image embedding 好”

不一定。

它在复杂文档和页面检索中很强，但成本也高。

如果只是普通图片库、产品图、截图粗召回，单向量 image embedding 往往更简单、足够用。

### 10.5 “表格可以靠图片 embedding 解决”

不建议。

表格的核心是结构和数值，应该优先做结构化解析。视觉检索可以作为补充，但不要替代行列数据处理。

## 11. 关键概念对照

| 概念 | 解决的问题 | 典型输入 | 典型输出 |
|---|---|---|---|
| Text embedding | 文本语义检索 | 文本 | 文本向量 |
| Image embedding | 图片视觉语义检索 | 图片 | 图片向量 |
| Multimodal embedding | 跨模态检索 | 文本、图片等 | 对齐向量 |
| CLIP / SigLIP | 图文对齐 | 图文对 | image/text encoder |
| Vision summary | 图片转文本描述 | 图片 | 摘要文本 |
| Unified VLM Backbone | 多模态理解和推理 | 图文/视频等 | 回答、摘要、结构化结果 |
| Multivector | 一个对象多个向量 | 文档页、文本、图片 | 多个向量 |
| Visual Late Interaction | 细粒度视觉文档检索 | query + 页面图 | 页面相关性分数 |
| ColPali / ColQwen | 页面级视觉文档检索 | PDF 页面图 + query | 相关页面 |
| RRF / 融合排序 | 多路召回合并 | 多个候选列表 | 融合后的候选 |

## 12. 学习路线

建议按下面顺序学习：

```text
1. 复习 text embedding、dense/sparse、hybrid search
2. 理解 CLIP：图文双塔和对比学习
3. 理解 image embedding：文搜图、图搜图
4. 理解 Vision summary：文本化多模态内容
5. 理解 multivector：一个对象多个向量
6. 理解 late interaction：token/patch 级别匹配
7. 理解 ColPali：复杂文档页面直接视觉检索
8. 理解多路召回融合和 rerank
9. 再结合具体项目选择轻方案或重方案
```

## 13. 核心总结

多模态 embedding 的核心不是“把图片也变成一串数字”，而是让不同模态的语义表示可以比较。

可以把几个层次分开：

```text
Vision summary：
  把视觉内容转成文本，复用文本 RAG。

Image-text embedding：
  把图片和文本放到同一语义空间，支持文搜图、图搜图。

Unified VLM Backbone：
  让模型更强地理解图片、视频、页面和图表。

Visual Late Interaction：
  让检索不只看整体向量，而是看查询 token 和视觉 patch 的细粒度匹配。
```

工程上最稳的策略通常是组合，而不是押注单一方案：

```text
OCR / ASR / 文档解析
+ Vision summary
+ text hybrid search
+ image embedding
+ metadata filter
+ rerank
+ 必要时引入 Visual Late Interaction
```

第一版优先做能跑通闭环的轻量方案；当真实数据证明普通图文检索无法覆盖复杂 PDF、表格或版式问题时，再引入 ColPali / ColQwen 这类重方案。

## 14. 参考资料

- CLIP: Learning Transferable Visual Models From Natural Language Supervision: https://arxiv.org/abs/2103.00020
- SigLIP: Sigmoid Loss for Language Image Pre-Training: https://arxiv.org/abs/2303.15343
- ColPali: Efficient Document Retrieval with Vision Language Models: https://arxiv.org/abs/2407.01449
- Qwen2.5-VL Technical Report: https://arxiv.org/abs/2502.13923
- Qdrant vectors and multivectors: https://qdrant.tech/documentation/concepts/vectors/
- Qdrant hybrid queries: https://qdrant.tech/documentation/concepts/hybrid-queries/
- A Survey of Multimodal Retrieval-Augmented Generation: https://arxiv.org/abs/2504.08748
