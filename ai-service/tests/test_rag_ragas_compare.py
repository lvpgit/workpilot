"""不安装 Ragas 或访问网关，验证历史输入还原、指标参数和失败续跑。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, Mock, patch

from evaluation.rag.experiments import ragas_compare as experiment


class RagasComparisonTest(IsolatedAsyncioTestCase):
    """检查对照实验是否只用原回答和原片段，且不会因单个指标失败重复付费。"""

    def test_restore_ranked_passages(self):
        """按原编号恢复两条片段，保留正文内部空行，拒绝缺失来源或错配的题目。"""
        content = ("用户问题：\n谁审批？\n\n知识片段：\n[来源 1]\n第一段\n\n补充说明\n\n"
                   "[来源 2]\n第二段\n\n历史视觉资源：\n无")
        record = {"caseId": "approval", "chunkIds": [9, 3], "messages": [{"role": "user", "content": content}]}
        self.assertEqual(experiment.extract_contexts(record, "谁审批？"), ["第一段\n\n补充说明", "第二段"])
        with self.assertRaisesRegex(ValueError, "提问"):
            experiment.extract_contexts(record, "谁提交？")
        record["chunkIds"].append(7)
        with self.assertRaisesRegex(ValueError, "来源编号"):
            experiment.extract_contexts(record, "谁审批？")

    async def test_resume_one_metric(self):
        """验证四类评分器看到的字段；空分数存为 null，只有调用失败才需要补跑。"""
        folder = Path(self.enterContext(TemporaryDirectory()))
        self.enterContext(patch("builtins.print"))
        inputs = {"user_input": "多久？", "reference": "一天", "response": "资料不足", "retrieved_contexts": ["材料"]}
        metrics = {name: Mock(ascore=AsyncMock(return_value=Mock(value=0.5))) for name in experiment.METRICS}
        metrics["Faithfulness"].ascore.return_value = Mock(value=float("nan"))
        metrics["ContextRecall"].ascore.side_effect = [TimeoutError("敏感正文"), Mock(value=0.0)]
        report = {"results": [{"caseId": "demo", "inputs": inputs, "ragas": {}, "errors": {}}]}
        await experiment.score_samples(report, metrics, folder)
        progress = (folder / "report.json").read_text(encoding="utf-8")
        self.assertNotIn("敏感正文", progress)
        self.assertNotIn("NaN", progress)
        report = json.loads(progress)
        row = report["results"][0]
        self.assertIsNone(row["ragas"]["Faithfulness"])
        self.assertEqual(row["errors"], {"ContextRecall": "TimeoutError"})
        await experiment.score_samples(report, metrics, folder)
        self.assertFalse(row["errors"])
        self.assertEqual(row["ragas"]["ContextRecall"], 0)
        self.assertEqual(metrics["ContextRecall"].ascore.await_count, 2)
        metrics["ContextPrecision"].ascore.assert_awaited_once_with(
            user_input="多久？", reference="一天", retrieved_contexts=["材料"])
        metrics["Faithfulness"].ascore.assert_awaited_once_with(
            user_input="多久？", response="资料不足", retrieved_contexts=["材料"])
        metrics["AnswerRelevancy"].ascore.assert_awaited_once_with(user_input="多久？", response="资料不足")
