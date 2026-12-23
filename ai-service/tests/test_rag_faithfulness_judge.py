"""离线校验忠实度裁判的校准实验，不访问模型服务。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from pydantic import TypeAdapter

from evaluation.rag.experiments.faithfulness_judge import DATASET, Sample, calibrate, main
from evaluation.rag.generation.faithfulness import IdVerification
from evaluation.rag.generation.faithfulness_prompts import PROMPTS


class FaithfulnessCalibrationTest(TestCase):
    """验证提取和核验互相独立，且缺失结果与判断错误分开统计。"""

    def setUp(self):
        """用真实样本构造一个会合并事实、核验时一律判为有依据的模拟裁判。"""
        self.samples = TypeAdapter(list[Sample]).validate_json(DATASET.read_bytes())
        extractions, verifications = [], []
        for sample in self.samples:
            claims = [{"claim": sample.answer, "answerQuote": sample.answer}] if sample.expected else []
            extractions.append({"claims": claims})
            if sample.expected:
                ref = {"messageIndex": 1, "quote": sample.messages[0]["content"]}
                verifications.append({"checks": [
                    {"index": i, "verdict": "supported", "reason": "模拟宽松判断", "evidence": [ref]}
                    for i in range(len(sample.expected), 0, -1)
                ]})
        self.extract = Mock(side_effect=extractions)
        self.verify = Mock(side_effect=verifications)

    def test_fixed_claims_and_no_label_leakage(self):
        """即便提取合并了多条事实，核验仍能覆盖全部固定陈述，且看不到预期标签。"""
        with patch("builtins.print"):
            report = calibrate(self.samples, self.extract, self.verify, version="v2")
        self.assertEqual(report["extraction"], {"total": 5, "evaluated": 5, "aligned": 1})
        self.assertEqual(report["verification"], {"total": 10, "evaluated": 10, "matched": 5})
        self.assertEqual(report["byVerdict"]["insufficient"], {"total": 2, "evaluated": 2, "matched": 0})
        self.assertEqual(report["byVerdict"]["contradicted"]["matched"], 0)
        for sample, call in zip(self.samples, self.extract.call_args_list, strict=True):
            self.assertEqual(json.loads(call.args[0][1]["content"]), {"answer": sample.answer})
        factual = [s for s in self.samples if s.expected]
        for sample, call in zip(factual, self.verify.call_args_list, strict=True):
            data = json.loads(call.args[0][1]["content"])
            self.assertEqual(set(data), {"messages", "claims"})
            self.assertEqual(data["claims"], [
                {"index": i, "claim": item.claim} for i, item in enumerate(sample.expected, 1)
            ])

    def test_failures_are_independent(self):
        """提取失败仍可核验，核验失败仍可检查引文；顺序变化不影响引文对齐。"""
        first, second = self.samples[:2]
        reversed_claims = [{"claim": item.claim, "answerQuote": item.anchor} for item in reversed(second.expected)]
        self.extract.side_effect = [TimeoutError("私密内容"), {"claims": reversed_claims}]
        self.verify.side_effect = [next(self.verify.side_effect), {"checks": []}]
        with patch("builtins.print"):
            report = calibrate([first, second], self.extract, self.verify, version="v2")
        self.assertEqual(report["extraction"], {"total": 2, "evaluated": 1, "aligned": 1})
        self.assertEqual(report["verification"], {"total": 4, "evaluated": 2, "matched": 1})
        one, two = report["results"]
        self.assertEqual(one["extractionError"], "TimeoutError")
        self.assertIsNone(one["quotesAligned"])
        self.assertEqual(len(one["checks"]), 2)
        self.assertTrue(two["quotesAligned"])
        self.assertIn("编号", two["verificationError"])

    def test_bad_quote_excludes_one_decision_only_in_v2(self):
        """一份有错引、一份全有效，比较两版统计，确保错误原文可复查但不算作有效判断。"""
        bad, good = next(self.verify.side_effect), next(self.verify.side_effect)
        bad["checks"][0]["evidence"] = [{"messageIndex": 1, "quote": "伪造的查询期限"}]
        extractions = [next(self.extract.side_effect), next(self.extract.side_effect)]
        with patch("builtins.print"):
            v2 = calibrate(self.samples[:2], Mock(side_effect=extractions), Mock(side_effect=[bad, good]), version="v2")
            legacy = Mock(side_effect=[bad, good])
            v1 = calibrate(self.samples[:2], Mock(side_effect=extractions), legacy, version="v1")
        self.assertEqual(v2["extraction"], v1["extraction"])
        self.assertEqual(v2["verification"], {"total": 4, "evaluated": 3, "matched": 2})
        self.assertEqual(v2["completeVerification"], {"total": 4, "evaluated": 2, "matched": 1})
        self.assertEqual(v2["completeVerification"], v1["verification"])
        self.assertEqual(v2["byVerdict"]["contradicted"], {"total": 1, "evaluated": 0, "matched": 0})
        valid, invalid = v2["results"][0]["checks"]
        self.assertTrue(valid["supported"])
        self.assertNotIn("supported", invalid)
        self.assertEqual(invalid["expectedVerdict"], "contradicted")
        self.assertIn("伪造的查询期限", invalid["error"])
        self.assertIn("陈述 2", invalid["error"])
        self.assertIn("消息 1", invalid["error"])
        self.assertIn("伪造的查询期限", v1["results"][0]["verificationError"])
        self.assertEqual(legacy.call_args.args[0][0]["content"], PROMPTS["v1"].verify)

    def test_check_dataset_before_any_call(self):
        """最后一题的短语无法定位时，在第一题调用前就停止。"""
        self.samples[-2].expected[0].anchor = "回答中没有这几个字"
        with self.assertRaisesRegex(ValueError, "唯一定位"):
            calibrate(self.samples, self.extract, self.verify)
        self.extract.assert_not_called()
        self.verify.assert_not_called()

    def test_v3_separates_verdict_and_evidence_coverage(self):
        """正确标签也可能引用了无关原文；错引和无效 ID 应分别记录，不能泄露标注。"""
        verify = Mock(return_value={"checks": [
            {"index": 1, "verdict": "supported", "reason": "只引用了用户的问题。", "evidenceIds": [1]},
            {"index": 2, "verdict": "contradicted", "reason": "不存在的资料。", "evidenceIds": [99]},
        ]})
        with patch("builtins.print"):
            report = calibrate(self.samples[:1], self.extract, verify)
        payload = json.loads(verify.call_args.args[0][1]["content"])
        self.assertEqual(set(payload), {"candidates", "claims"})
        self.assertTrue(all(set(c) == {"id", "role", "text"} for c in payload["candidates"]))
        self.assertTrue(all(set(c) == {"index", "claim"} for c in payload["claims"]))
        self.assertEqual(report["verification"], {"total": 2, "evaluated": 1, "matched": 1})
        self.assertEqual(report["evidenceCoverage"], {"total": 2, "covered": 0})
        self.assertEqual(report["completeVerification"]["evaluated"], 0)
        first, second = report["results"][0]["checks"]
        self.assertEqual(first["missingEvidence"], ["应先查询第三方支付渠道状态"])
        self.assertIn("99", second["error"])
        self.assertNotIn("supported", second)

    @patch("evaluation.rag.experiments.faithfulness_judge.get_llm_model")
    def test_cli_preserves_original_report(self, get_model):
        """预览不调用模型，真实入口分步生成报告，判错不算运行失败且禁止覆盖。"""
        # 依次给退款、借款、出差、导出四题选择证据，纯拒答不触发核验。
        selections = [[[1, 2], [3]], [[2], []], [[1], [1], [1], []], [[2], [3]]]
        self.verify.side_effect = [{"checks": [
            {"index": i, "verdict": item.verdict, "reason": "模拟判断", "evidenceIds": ids}
            for i, (item, ids) in enumerate(zip(sample.expected, group, strict=True), 1)
        ]} for sample, group in zip(self.samples[:-1], selections, strict=True)]
        get_model.return_value.with_structured_output.side_effect = [
            Mock(invoke=self.extract), Mock(invoke=self.verify),
        ]
        with TemporaryDirectory() as folder, patch("sys.stdout"), patch("sys.stderr"):
            output = Path(folder) / "report.json"
            args = ["faithfulness_judge", "--output", str(output)]
            with patch("sys.argv", [*args, "--preview"]):
                main()
            get_model.assert_not_called()
            self.assertFalse(output.exists())
            with patch("sys.argv", args):
                main()
                report = json.loads(output.read_text(encoding="utf-8"))
                self.assertEqual(get_model.return_value.with_structured_output.call_args.args, (IdVerification,))
                self.assertEqual(report["judgePromptVersion"], "faithfulness-v3")
                self.assertEqual(report["verification"]["matched"], 10)
                self.assertEqual(report["evidenceCoverage"], {"total": 8, "covered": 8})
                self.assertEqual(self.verify.call_count, 4)
                self.assertEqual(report["completeVerification"], report["verification"])
                with self.assertRaises(SystemExit):
                    main()
                get_model.assert_called_once()
