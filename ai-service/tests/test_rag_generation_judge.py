"""用模拟裁判验证要点判定、题目对齐和命令行输出，不请求真实模型。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from pydantic import TypeAdapter

from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import HistoryTurn, load_dataset
from evaluation.rag.experiments.fact_judge import Sample, calibrate
from evaluation.rag.generation.judge import (
    FactJudgment, InvalidJudgment, compare_verdicts, judge_facts, main, match_answers, review_answers,
)
from evaluation.rag.generation.runner import GenerationRecord, GenerationRun


class FactJudgeTest(TestCase):
    """检查同一道题的两份回答是否各自独立评阅，并按题集顺序保存判定。"""

    def setUp(self):
        """准备含两个要点的退款题、两组不同回答，以及一份乱序的裁判结果。"""
        self.path = DATASETS_DIR / "dev-refund.json"
        self.dataset = load_dataset(self.path)
        self.case = self.dataset.cases[1]
        self.row = GenerationRecord(
            case_id=self.case.id, group="reference", chunk_ids=[172],
            messages=[{"role": "user", "content": self.case.input.question + "\n仅回答模型可见的片段"}],
            answer="一般要 1 到 7 个工作日。", latency_ms=10, error=None,
        )
        self.run = GenerationRun(
            split=self.dataset.split, corpus_version=self.dataset.corpus_version,
            input_file="cases.json", retrieval_file=None, provider="test", model="demo", prompt_version="v1",
            results=[self.row, self.row.model_copy(update={"group": "retrieved", "answer": "我不知道。"})],
        )
        self.checks = [
            {"index": 2, "answerQuote": "", "verdict": "missing", "reason": "未说明先查哪里。"},
            {"index": 1, "answerQuote": "1 到 7 个工作日", "verdict": "correct", "reason": "到账周期准确。"},
        ]

    def test_one_call_for_all_facts_and_restore_order(self):
        """一次调用包含历史和评分标准，不暴露组别、片段和另一份回答，按编号恢复原顺序。"""
        self.case.input.history = [HistoryTurn(user_message="关于退款", assistant_answer="请问具体问题？")]
        invoke = Mock(return_value=FactJudgment(checks=self.checks))
        checks = judge_facts(self.case, self.row.answer, invoke)
        invoke.assert_called_once()
        system, user = invoke.call_args.args[0]
        self.assertEqual(system["role"], "system")
        data = json.loads(user["content"])
        self.assertEqual(set(data), {"question", "history", "referenceAnswer", "requiredFacts", "answer"})
        self.assertEqual(data["history"][0]["userMessage"], "关于退款")
        self.assertEqual(data["answer"], self.row.answer)
        self.assertEqual(data["referenceAnswer"], self.case.gold.reference_answer)
        self.assertEqual([item["index"] for item in data["requiredFacts"]], [1, 2])
        self.assertNotIn("仅回答模型可见的片段", user["content"])
        self.assertEqual([c["verdict"] for c in checks], ["correct", "missing"])
        self.assertEqual([c["answerQuote"] for c in checks], ["1 到 7 个工作日", ""])
        self.assertEqual([c["fact"] for c in checks], [f.fact for f in self.case.gold.required_facts])

    def test_formatted_quote_is_restored_from_answer(self):
        """裁判省略空格和加粗标记时，报告保存回答里的连续原文，漏答仍必须没有引文。"""
        missing, correct = self.checks
        answer = "一般要 **1 到 7 个工作日**，请留意到账时间。"
        checks = [dict(correct, answerQuote="一般要1到7个工作日。"), dict(missing, answerQuote=" ")]
        judged = judge_facts(self.case, answer, Mock(return_value={"checks": checks}))
        self.assertEqual(judged[0]["answerQuote"], "一般要 **1 到 7 个工作日**，")
        self.assertEqual(judged[1]["answerQuote"], "")

    def test_quote_must_come_from_answer_not_reference(self):
        """裁判引用参考答案、改写原文、留空或给漏答项填引用时，整份评阅无效。"""
        missing, correct = self.checks
        for checks in (
            [correct, dict(missing, verdict="correct", answerQuote="先查询第三方支付渠道状态")],
            [dict(correct, answerQuote="1至7个工作日"), missing],
            [dict(correct, answerQuote=""), missing],
            [dict(correct, verdict="incorrect", answerQuote=" "), missing],
            [correct, dict(missing, answerQuote="一般")],
        ):
            with self.subTest(checks=checks), self.assertRaises(InvalidJudgment):
                judge_facts(self.case, self.row.answer, Mock(return_value={"checks": checks}))

    def test_quote_proves_presence_not_correctness(self):
        """原句即使答错也能引用；伪造引文只让当前评阅失败，不应改判为漏答。"""
        missing, first = self.checks
        self.run.results[1].answer = "需要 70 个工作日。"
        bad = dict(first, answerQuote="先查询第三方支付渠道状态")
        wrong = dict(first, answerQuote="70 个工作日", verdict="incorrect", reason="时间不符。")
        invoke = Mock(side_effect=[{"checks": [bad, missing]}, {"checks": [wrong, missing]}])
        with patch("builtins.print"):
            failed, judged = review_answers(match_answers(self.dataset, self.run), invoke)
        self.assertIn("要点 1", failed["error"])
        self.assertEqual(failed["factChecks"], [])
        self.assertEqual(judged["factChecks"][0]["verdict"], "incorrect")
        self.assertEqual(judged["factChecks"][0]["answerQuote"], "70 个工作日")

    def test_invalid_judgment_is_not_a_missing_fact(self):
        """漏判、重复编号、越界、空理由和非法结论都不能变成有效的评分数据。"""
        second, first = self.checks
        for checks in (
            [first], [first, first], [first, dict(second, index=3)],
            [first, dict(second, reason=" ")], [first, dict(second, verdict="unknown")],
        ):
            with self.subTest(checks=checks), self.assertRaises(ValueError):
                judge_facts(self.case, self.row.answer, Mock(return_value={"checks": checks}))

    def test_mismatched_batch_is_rejected(self):
        """不同语料版本、未知题号、原问题不符或重复回答都在调用裁判前被拒绝。"""
        for change in (
            {"corpus_version": "other"}, {"results": [self.row, self.row]},
            {"results": [self.row.model_copy(update={"case_id": "unknown"})]},
            {"results": [self.row.model_copy(update={"messages": [{"role": "user", "content": "别的问题"}]})]},
        ):
            with self.subTest(change=change), self.assertRaises(ValueError):
                match_answers(self.dataset, self.run.model_copy(update=change))

    def test_skip_failed_generation_but_review_refusal(self):
        """采集失败不请求裁判，正常回答“不知道”仍然需要评阅。"""
        self.row.error = "超时"
        self.row.answer = None
        invoke = Mock(return_value={"checks": [dict(c, answerQuote="", verdict="missing") for c in self.checks]})
        with patch("builtins.print"):
            failed, refusal = review_answers(match_answers(self.dataset, self.run), invoke)
        invoke.assert_called_once()
        self.assertTrue(failed["error"])
        self.assertEqual(failed["factChecks"], [])
        self.assertIsNone(refusal["error"])
        self.assertEqual(len(refusal["factChecks"]), 2)

    def test_compare_only_same_answers_and_facts(self):
        """对照旧评阅时按组别匹配，仅报告同一回答、同一要点的改判，失败不算改判。"""
        row = {
            "caseId": "refund", "group": "reference", "answer": "不超过一天", "error": None,
            "factChecks": [{"fact": "超过一天", "verdict": "correct"}],
        }
        other = dict(row, group="retrieved")
        changed = dict(row, factChecks=[{"fact": "超过一天", "verdict": "incorrect"}])
        lines = compare_verdicts([other, row], [changed, dict(other, error="调用失败")])
        self.assertIn("可比要点 1 项，改判 1 项，跳过 1 份回答", lines[0])
        self.assertIn("correct -> incorrect", lines[1])
        for edited in (dict(row, answer="超过一天"), dict(row, factChecks=[])):
            self.assertIn("可比要点 0 项", compare_verdicts([row], [edited])[0])

    @patch("evaluation.rag.generation.judge.get_llm_model")
    def test_preview_and_partial_report(self, get_model):
        """预览不调用模型；单份失败时保存其余判定，不泄漏异常原文或覆盖已有文件。"""
        with TemporaryDirectory() as directory, patch("builtins.print"), patch("sys.stderr"):
            source = Path(directory) / "cases-answers.json"
            source.write_text(self.run.model_dump_json(by_alias=True), encoding="utf-8")
            argv = ["judge", str(source), "--dataset", str(self.path)]
            old = source.with_name("cases-facts.json")
            old.write_text("第一版", encoding="utf-8")
            output = source.with_name("cases-facts-v2.json")
            with patch("sys.argv", [*argv, "--preview"]):
                main()
            get_model.assert_not_called()
            self.assertFalse(output.exists())

            structured = get_model.return_value.with_structured_output
            missing = [dict(c, answerQuote="", verdict="missing") for c in self.checks]
            structured.return_value.invoke.side_effect = [TimeoutError("敏感信息"), {"checks": missing}]
            with patch("sys.argv", argv), self.assertRaises(SystemExit) as status:
                main()
            self.assertEqual(status.exception.code, 1)
            structured.assert_called_once_with(FactJudgment)
            text = output.read_text(encoding="utf-8")
            report = json.loads(text)
            self.assertEqual(report["judgePromptVersion"], "required-facts-v2")
            self.assertEqual(old.read_text(encoding="utf-8"), "第一版")
            first, second = report["results"]
            self.assertNotIn("敏感信息", text)
            self.assertIn("TimeoutError", first["error"])
            self.assertIsNone(second["error"])
            self.assertNotIn("claimChecks", second)
            self.assertNotIn("relevant", second)
            with patch("sys.argv", argv), self.assertRaises(SystemExit):
                main()
            get_model.assert_called_once()
            self.assertEqual(output.read_text(encoding="utf-8"), text)


class JudgeCalibrationTest(TestCase):
    """检查独立样本的预期判定只参与本地统计，且调用失败不会被算成判定不一致。"""

    def test_calibration_does_not_leak_expected_labels(self):
        """读取真实校准题，用模拟输出分别覆盖答对、误判、漏答和一次调用失败。"""
        dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
        samples = TypeAdapter(list[Sample]).validate_json((DATASETS_DIR / "dev-fact-judge.json").read_bytes())
        responses = []
        for sample in samples:
            # 模拟裁判把交换顺序的时限也当作正确，验证不能把实际判断替换为预期标签。
            checks = [
                {"index": index, "answerQuote": "" if label == "missing" else sample.answer,
                 "verdict": "missing" if label == "missing" else "correct", "reason": "模拟判定"}
                for index, label in enumerate(sample.expected, start=1)
            ]
            responses.append({"checks": checks})
        responses[-1] = TimeoutError()
        invoke = Mock(side_effect=responses)
        with patch("builtins.print"):
            report = calibrate(dataset, samples, invoke)
        self.assertEqual((report["total"], report["evaluated"], report["matched"]), (8, 6, 4))
        self.assertIn("TimeoutError", report["results"][-1]["error"])
        for call in invoke.call_args_list:
            data = json.loads(call.args[0][1]["content"])
            self.assertNotIn("expected", data)
            self.assertNotIn("id", data)

    def test_check_all_labels_before_calling_model(self):
        """校准标签数量必须和必答要点数量相同，检查失败不能触发调用。"""
        dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
        sample = Sample(id="incomplete", case_id="export-two-clocks", answer="只答一问", expected=["correct"])
        invoke = Mock()
        with self.assertRaisesRegex(ValueError, "预期标签数量"):
            calibrate(dataset, [sample], invoke)
        invoke.assert_not_called()
