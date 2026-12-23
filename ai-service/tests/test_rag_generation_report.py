"""用本地小样本验证三份裁判报告的对齐、失败处理和离线计分。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from evaluation.rag.generation import CALIBRATION_DIR, SAMPLE_ANSWERS, SAMPLE_DIR, faithfulness_path
from evaluation.rag.generation.metrics import score_review
from evaluation.rag.generation.report import build_report, main


class GenerationReportTest(TestCase):
    """检查统一报告以原始回答为准，只有两组都评阅成功的题目参与配对平均。"""

    def setUp(self):
        """构造两道题、四份回答和三份独立评阅，测试不依赖本地真实报告。"""
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "batch-answers.json"
        self.paths = {
            "facts": self.path.with_name("batch-facts-v2.json"),
            "faithfulness": self.path.with_name("batch-faithfulness-v3.json"),
            "relevancy": self.path.with_name("batch-relevancy.json"),
        }
        rows = [
            {"caseId": case, "group": group, "answer": f"{case} 的 {group} 回答", "error": None}
            for case in ("q1", "q2") for group in ("reference", "retrieved")
        ]
        batch = {"split": "dev", "corpusVersion": "v1"}
        self.run = {**batch, "model": "demo", "promptVersion": "v1", "results": rows}
        self.reports = {}
        for name in self.paths:
            self.reports[name] = {
                **batch, "sourceFile": self.path.name, "judgeProvider": "test", "judgeModel": "judge",
                "judgePromptVersion": name, "results": [dict(row) for row in rows],
            }
        for name in ("facts", "relevancy"):
            self.reports[name]["dataset"] = "dev.json"
        self.facts = self.reports["facts"]["results"]
        self.faith = self.reports["faithfulness"]["results"]
        self.relevance = self.reports["relevancy"]["results"]
        for a, b, c in zip(self.facts, self.faith, self.relevance, strict=True):
            a.update(question=a["caseId"], factChecks=[{"verdict": "correct"}])
            b.update(status="COMPLETED", claimChecks=[{"supported": True}], faithfulness=0)
            c.update(question=c["caseId"], relevant=True, relevanceReason="直接回应了问题。")

    def write_inputs(self):
        """把当前样本写入临时目录，供合并函数和命令行读取同一份输入。"""
        self.path.write_text(json.dumps(self.run), encoding="utf-8")
        for name, path in self.paths.items():
            path.write_text(json.dumps(self.reports[name]), encoding="utf-8")

    def test_sample_and_other_batches_use_separate_paths(self):
        """仅三题样例引用历史重试报告，其他批次即使重名也只读取本目录的结果。"""
        self.assertNotEqual(SAMPLE_DIR, CALIBRATION_DIR)
        self.assertEqual(faithfulness_path(SAMPLE_ANSWERS, "v3"), SAMPLE_DIR / "three-cases-faithfulness-v3-retry.json")
        other = self.path.with_name(SAMPLE_ANSWERS.name)
        self.assertEqual(faithfulness_path(other, "v3"), other.with_name("three-cases-faithfulness-v3.json"))
        self.assertEqual(faithfulness_path(other, "v1"), other.with_name("three-cases-faithfulness.json"))

    def test_reordered_reviews_and_recalculation(self):
        """打乱各报告的顺序，检查跑题和错误要点均归到原回答，裁判旧分数被忽略。"""
        self.facts[1]["factChecks"] = [{"verdict": "incorrect"}, {"verdict": "missing"}]
        self.relevance[1]["relevant"] = False
        self.relevance.reverse()
        self.faith[0], self.faith[1] = self.faith[1], self.faith[0]
        self.write_inputs()
        report = build_report(self.path, **self.paths)
        self.assertEqual(report["reviewStats"], {"total": 4, "completed": 4, "successRate": 1})
        self.assertEqual(report["results"][1]["scores"], {
            "correctness": 0, "completeness": 0.5, "correctFactCoverage": 0,
            "faithfulness": 1, "answerRelevancy": 0,
        })
        self.assertEqual(report["summary"]["retrieved"]["macroAverage"]["answerRelevancy"], 0.5)
        self.assertEqual(report["summary"], score_review(report)["summary"])

    def test_failed_partial_and_missing_judgments(self):
        """失败、部分核验和漏评都留在分母，另一组的有效单题分数保留但不参与配对。"""
        self.facts[0].update(error="调用失败", factChecks=[])
        self.faith[1].update(status="PARTIAL", validClaimFaithfulness=1)
        self.relevance.pop(2)
        self.write_inputs()
        report = build_report(self.path, **self.paths)
        self.assertEqual(report["reviewStats"], {"total": 4, "completed": 1, "successRate": 0.25})
        failed, partial, missing, valid = report["results"]
        self.assertIn("调用失败", failed["error"])
        self.assertEqual(partial["status"], "PARTIAL")
        self.assertIn("缺少评阅记录", missing["error"])
        self.assertTrue(all(row["scores"] is None for row in (failed, partial, missing)))
        self.assertEqual(valid["scores"]["correctness"], 1)
        self.assertEqual(report["summary"]["retrieved"]["cases"], 0)

    def test_no_claims_is_not_a_failed_review(self):
        """没有可核实陈述时忠实度不适用；有陈述但无依据时忠实度应为零。"""
        self.faith[0].update(status="NO_CLAIMS", claimChecks=[])
        self.faith[2].update(claimChecks=[{"supported": False}])
        self.write_inputs()
        report = build_report(self.path, **self.paths)
        self.assertEqual(report["reviewStats"]["completed"], 4)
        self.assertIsNone(report["results"][0]["scores"]["faithfulness"])
        self.assertEqual(report["summary"]["reference"]["macroAverage"]["faithfulness"], 0)

    def test_reject_mismatched_inputs(self):
        """采集来源、题集、原文、题号或组别错配时拒绝合并，不能跨批次拼出有效分数。"""
        for target, field, value in (
            (self.reports["facts"], "dataset", "other.json"),
            (self.reports["relevancy"], "sourceFile", "other-answers.json"),
            (self.reports["faithfulness"], "corpusVersion", "old"),
            (self.facts[1], "answer", "另一份回答"),
            (self.faith[0], "caseId", "unknown"),
            (self.relevance[1], "question", "另一道题"),
            (self.relevance[0], "group", "retrieved"),
        ):
            with self.subTest(field=field), patch.dict(target, {field: value}):
                self.write_inputs()
                with self.assertRaises(ValueError):
                    build_report(self.path, **self.paths)

    def test_cli_keeps_incomplete_report_and_protects_existing_output(self):
        """评阅不完整时先保存报告再返回失败，重复执行不覆盖之前的结果。"""
        self.relevance[0].update(relevant=None, error="判断失败")
        self.write_inputs()
        output = self.path.with_name("batch-report.json")
        with patch("sys.argv", ["report", str(self.path)]), patch("builtins.print"), patch("sys.stderr"):
            with self.assertRaises(SystemExit) as failed:
                main()
            self.assertEqual(failed.exception.code, 1)
            original = output.read_text(encoding="utf-8")
            self.assertEqual(json.loads(original)["summary"]["reference"]["cases"], 1)
            with self.assertRaises(SystemExit) as repeated:
                main()
            self.assertEqual(repeated.exception.code, 2)
            self.assertEqual(output.read_text(encoding="utf-8"), original)
