"""验证生成评测中必答要点、事实依据和切题判断的计分规则。"""

from unittest import TestCase

from evaluation.rag.generation.metrics import AnswerReview, score_answer, score_review


def record(case_id: str, group: str, verdicts: list[str], supported: list[bool], relevant: bool = True) -> dict:
    """用题号、组别和三类判断构造一条评阅记录，不依赖本地评阅文件。"""
    return {
        "caseId": case_id,
        "group": group,
        "factChecks": [{"verdict": verdict} for verdict in verdicts],
        "claimChecks": [{"supported": value} for value in supported],
        "relevant": relevant,
    }


class GenerationMetricsTest(TestCase):
    """检查单题分母、无可评分内容时的处理及两组平均分。"""

    def test_incorrect_is_answered_but_missing_is_not(self):
        """三个要点中答对一个、答错一个、漏答一个，三个要点指标应各不相同。"""
        row = record("q1", "reference", ["correct", "incorrect", "missing"], [True, True, True, False])
        self.assertEqual(score_answer(AnswerReview.model_validate(row)), {
            "correctness": 1 / 2,
            "completeness": 2 / 3,
            "correctFactCoverage": 1 / 3,
            "faithfulness": 3 / 4,
            "answerRelevancy": 1,
        })

    def test_no_answered_facts_or_claims(self):
        """漏答全部要点且没有事实陈述时，正确率和忠实度不适用，其余指标仍可计算。"""
        row = record("q1", "retrieved", ["missing"], [], relevant=False)
        self.assertEqual(score_answer(AnswerReview.model_validate(row)), {
            "correctness": None, "completeness": 0, "correctFactCoverage": 0,
            "faithfulness": None, "answerRelevancy": 0,
        })

    def test_recompute_without_old_scores(self):
        """出差差额答对但缺少制度依据时，旧分数不能影响本次重算。"""
        row = record("trip", "retrieved", ["correct"], [True, True, True, False])
        row["scores"] = {"faithfulness": 1}
        report = score_review({"results": [row], "summary": {"retrieved": "旧结果"}})
        scores = report["results"][0]["scores"]
        self.assertEqual(scores["correctness"], 1)
        self.assertEqual(scores["faithfulness"], 0.75)
        self.assertEqual(report["summary"]["retrieved"]["cases"], 0)

    def test_macro_average_only_uses_paired_questions(self):
        """两组只对共同成功的题逐题平均，每项排除空值，保留零分。"""
        rows = [
            record("q1", "reference", ["correct", "correct"], [True, True]),
            record("q2", "reference", ["incorrect"], [False]),
            record("q1", "retrieved", ["missing", "missing"], [], relevant=False),
            record("q2", "retrieved", ["correct"], []),
            record("q3", "reference", ["correct"], [True]),
            {"caseId": "q3", "group": "retrieved", "error": "调用超时"},
        ]
        summary = score_review({"results": rows})["summary"]
        self.assertEqual(summary["reference"]["cases"], 2)
        self.assertEqual(summary["reference"]["macroAverage"]["faithfulness"], 0.5)
        self.assertEqual(summary["retrieved"]["macroAverage"], {
            "correctness": 1, "completeness": 0.5, "correctFactCoverage": 0.5,
            "faithfulness": None, "answerRelevancy": 0.5,
        })

    def test_invalid_or_duplicate_judgments(self):
        """拒绝空要点、未知判定、非布尔值和重复记录，避免把无效标注算成分数。"""
        row = record("q1", "reference", ["correct"], [True])
        for change in (
            {"factChecks": []}, {"factChecks": [{"verdict": "unknown"}]},
            {"claimChecks": [{"supported": "false"}]}, {"relevant": 1},
        ):
            with self.subTest(change=change), self.assertRaises(ValueError):
                score_review({"results": [{**row, **change}]})
        with self.assertRaisesRegex(ValueError, "重复评分"):
            score_review({"results": [row, row]})

    def test_incomplete_reviews_are_not_paired(self):
        """部分评阅及失败记录即使没有顶层 error 或带有诊断分，也不参与正式配对。"""
        rows = [record("ok", group, ["correct"], [False]) for group in ("retrieved", "reference")]
        for status in ("PARTIAL", "FAILED"):
            rows.append(record(status, "reference", ["correct"], [True]))
            rows.append({"caseId": status, "group": "retrieved", "status": status, "validClaimFaithfulness": 1})
        report = score_review({"results": rows})
        for group in report["summary"].values():
            self.assertEqual(group["cases"], 1)
            self.assertEqual(group["macroAverage"]["faithfulness"], 0)
