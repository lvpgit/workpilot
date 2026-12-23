"""用临时报告验证错误案例的逐项分类、跨批次校验和离线命令。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from evaluation.rag.generation.bad_cases import analyze, latest_report, main


class BadCasesTest(TestCase):
    """确保分类依据是同一题、同一批回答和同一组检索片段。"""

    def setUp(self):
        """准备一题两个要点的完整配对，各测试按需修改其中一组的判断。"""
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root = Path(folder.name)
        self.answers = root / "demo-answers.json"
        self.report = root / "demo-report.json"
        self.retrieval = root / "search.json"
        batch = {"split": "dev", "corpusVersion": "v1"}
        records = [
            {"caseId": "q1", "group": group, "chunkIds": [3, 1], "answer": group}
            for group in ("reference", "retrieved")
        ]
        self.answers.write_text(json.dumps({**batch, "results": records}), encoding="utf-8")
        reviews = []
        for row in records:
            reviews.append({
                **row, "question": "分别何时提交？", "history": [], "error": None,
                "scores": {"correctFactCoverage": 1}, "relevant": True, "relevanceReason": "切题",
                "factChecks": [
                    {"fact": fact, "verdict": "correct", "answerQuote": fact, "reason": "符合要求"}
                    for fact in ("十天", "三十天")
                ],
                "claimChecks": [],
            })
        self.actual = reviews[1]
        self.generation = {**batch, "sourceFile": self.answers.name, "results": reviews[::-1]}
        self.final = {"ranking": [3, 1], "missingFacts": [], "unknownChunkIds": []}
        case = {"caseId": "q1", "question": "分别何时提交？", "missingRanking": False, "stages": {"final": self.final}}
        self.search = {"run": batch, "cases": [case]}

    def evaluate(self):
        """把修改后的两个报告写入临时目录，返回与命令行相同的分析结果。"""
        self.report.write_text(json.dumps(self.generation), encoding="utf-8")
        self.retrieval.write_text(json.dumps(self.search), encoding="utf-8")
        return analyze(self.answers, self.report, self.retrieval)

    def test_mixed_evidence_and_review(self):
        """同一题的两个错项分属不同环节；同句有依据但要点不达标时保留两份理由。"""
        self.final["missingFacts"] = ["十天"]
        self.actual["factChecks"][0].update(verdict="missing", answerQuote="")
        self.actual["factChecks"][1].update(verdict="incorrect", reason="缺少起算日期")
        self.actual["scores"]["correctFactCoverage"] = 0
        self.actual["claimChecks"] = [
            {"supported": True, "verdict": "supported", "answerQuote": "三十天", "reason": "期限有依据"}
        ]
        data = self.evaluate()
        self.assertEqual((data["paired"], data["factErrors"], data["lowerCoverage"]), (1, 1, 1))
        case = data["cases"][0]
        self.assertEqual(case["issues"], ["missingEvidence", "availableEvidence", "judgeReview"])
        self.assertEqual([f["issue"] for f in case["factProblems"]], ["missingEvidence", "availableEvidence"])
        self.assertEqual(case["reviewQuotes"][0]["claimReason"], "期限有依据")

    def test_extra_claims_and_relevance(self):
        """即使所有要点答对，也能发现额外陈述缺乏依据和跑题；同类问题按题去重。"""
        self.actual.update(relevant=False, relevanceReason="偏离主题")
        self.actual["claimChecks"] = [
            {"supported": False, "verdict": verdict, "answerQuote": "额外说明"}
            for verdict in ("insufficient", "contradicted")
        ]
        data = self.evaluate()
        self.assertEqual(data["factErrors"], 0)
        self.assertEqual(data["counts"]["unsupported"], 1)
        self.assertEqual(data["cases"][0]["issues"], ["unsupported", "offTopic"])

    def test_unpaired_is_not_a_bad_answer(self):
        """任一组评阅失败时保留原因，不把另一组的错误计入分类。"""
        self.generation["results"][1].update(error="评阅失败", scores=None)
        self.actual["factChecks"][0]["verdict"] = "incorrect"
        data = self.evaluate()
        self.assertEqual(data["pending"]["q1"]["reference"], "评阅失败")
        self.assertEqual((data["paired"], data["cases"]), (0, []))

    def test_reject_unrelated_sources(self):
        """版本、片段顺序、原始回答或要点不同的报告不能用于诊断。"""
        for row, key, value in (
            (self.search["run"], "corpusVersion", "old"), (self.final, "ranking", [1, 3]),
            (self.actual, "answer", "新回答"), (self.final, "missingFacts", ["旧要点"]),
        ):
            with self.subTest(field=key), patch.dict(row, {key: value}), self.assertRaises(ValueError):
                self.evaluate()

    def test_command_uses_latest_complete_round(self):
        """按数字轮次找到最近的汇总，跳过未完成轮次，重复执行不改动原报告。"""
        self.assertEqual(self.evaluate()["cases"], [])
        self.assertEqual(latest_report(self.answers), self.report)
        folder = self.answers.parent / "demo-retries"
        for number in ("9", "10", "11"):
            (folder / number).mkdir(parents=True)
        for number in ("9", "10"):
            (folder / number / self.report.name).write_bytes(self.report.read_bytes())
        self.assertEqual(latest_report(self.answers), folder / "10" / self.report.name)
        args = [str(self.answers), "--retrieval", str(self.retrieval)]
        with patch("builtins.print"):
            main(args)
            main(args)
        output = folder / "10" / "demo-bad-cases"
        self.assertIn("成功配对 1 题", (output / "report.md").read_text(encoding="utf-8"))
        self.assertEqual(json.loads((output / "report.json").read_bytes())["cases"], [])
