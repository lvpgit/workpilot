# 文本检索评测语料

只导入 [documents/](documents/) 下的 Markdown 文件，不导入本说明。文档采用虚构的企业制度，金额、时限和错误码仅供练习。按当前后端 Markdown 解析和切分逻辑，26 份文档共得到 309 个文本片段。

| 主题 | 文档数 | 适合区分的场景 |
| --- | ---: | --- |
| 账号与权限 | 4 | 密码锁定、风险限制、远程接入、数据导出 |
| 支付与售后 | 7 | 已扣款未支付、退款处理中、渠道成功但未到账 |
| 财务与采购 | 4 | 客户开票、员工报销、借款核销、供应商付款 |
| 人事与考勤 | 3 | 漏卡、请假、调休、离职交接 |
| 生产运维 | 4 | 告警认领、故障响应、发布回退、恢复目标 |
| 工单服务 | 4 | 派单、SLA 计时、验收重开、投诉补偿 |

## 导入与评测

1. 保留原文件名。优先使用独立的测试知识库；复用已有库时，先核对同名文档。内容一致则跳过，内容有变则上传新版本，不重复新建。例如已有相同的《订单退款与售后处理规范》时，只需补其余 25 份。
2. 等待索引成功，核对生效版本。309 是本目录单独切分的结果，不是混合其他文档后的库内总数。聊天附件的图片、PDF 页面图和视频帧向量不计入文本片段。
3. 用实际入库的片段重新匹配评测证据，不沿用旧的 chunk ID。对比不同检索策略时，固定文档版本、切分规则和问题集。

## 配套开发集

[综合开发集](../ai-service/evaluation/datasets/dev-workpilot.json) 覆盖上述 26 份文档。60 道题包括单一事实 15 道，多章节、跨文档、易混淆规则各 10 道，口语改写、多轮追问、无答案各 5 道。[账号示例](../ai-service/evaluation/datasets/dev.json) 和 [退款示例](../ai-service/evaluation/datasets/dev-refund.json) 保留用于小规模调试。

在 `ai-service/` 目录执行：

```powershell
# 映射证据到当前 MySQL 片段，不调用模型
python -m evaluation.rag.core.evidence_mapper evaluation/datasets/dev-workpilot.json
# 采集实际排名（调用模型），再生成报告
python -m evaluation.rag.retrieval.runner evaluation/datasets/dev-workpilot.json
python -m evaluation.rag.retrieval.evaluator evaluation/datasets/dev-workpilot.json --k 3 --report
```

全部证据匹配时，55 道可回答题参与检索评分。5 道无答案题也查库，但不计入检索指标；扩充语料后要复核这些问题是否仍缺少依据。采集器只检索本轮原话，5 道追问衡量的是未使用历史时的表现。

部分内容沿用了既有示例和微调样本中的制度表述，适合开发调试和回归，不宜直接作为微调效果的独立测试集。
