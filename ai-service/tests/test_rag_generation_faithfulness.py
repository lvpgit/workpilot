"""用模拟裁判检查提取、核验和忠实度报告，不访问外部服务。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from evaluation.rag.generation.faithfulness import IdVerification, main, match_answer_quote, review_answer
from evaluation.rag.generation.faithfulness_prompts import PROMPTS
from evaluation.rag.generation.metrics import AnswerReview, score_answer
from evaluation.rag.generation.runner import GenerationRecord, GenerationRun


class FaithfulnessTest(TestCase):
    """验证裁判只根据当次输入核验陈述，能区分无依据、无法评分和调用失败。"""

    def setUp(self):
        """准备一份可以算出差额、但没有付款规定的出差报销问答。"""
        self.row = GenerationRecord(
            case_id="trip", group="retrieved", chunk_ids=[123], latency_ms=1, error=None,
            messages=[
                {"role": "system", "content": "系统指令"},
                {"role": "user", "content": "预借了 2000 元，核准了 2500 元。"},
                {"role": "assistant", "content": "两笔钱需要一起核销。"},
                {"role": "user", "content": "应付多少钱？\n知识片段：仅说明报销流程。"},
            ],
            answer="两笔钱相差 500 元。财务只付差额。",
        )
        self.amount = {"claim": "差额为 500 元", "answerQuote": "相差 500 元"}
        self.rule = {"claim": "财务只付差额", "answerQuote": "财务只付差额"}
        self.calculation = {
            "index": 1, "verdict": "supported", "reason": "2500 减去 2000 得 500。",
            "evidence": [{"messageIndex": 2, "quote": "预借了 2000 元，核准了 2500 元"}],
        }
        self.unknown = {"index": 2, "verdict": "insufficient", "reason": "缺少付款规定。", "evidence": []}
        self.extract = Mock(return_value={"claims": [self.amount, self.rule]})
        self.verify = Mock(return_value={"checks": [self.unknown, self.calculation]})
        self.id_checks = [
            {"index": 2, "verdict": "insufficient", "reason": "缺少付款规定。", "evidenceIds": []},
            {"index": 1, "verdict": "supported", "reason": "差额可计算。", "evidenceIds": [1]},
        ]

    def test_two_isolated_calls_and_shared_score(self):
        """两步各调用一次，核验只收到原始对话与编号陈述，乱序结果按提取顺序计分。"""
        result = review_answer(self.row, self.extract, self.verify, version="v2")
        self.extract.assert_called_once()
        self.verify.assert_called_once()
        self.assertEqual(json.loads(self.extract.call_args.args[0][1]["content"]), {"answer": self.row.answer})
        data = json.loads(self.verify.call_args.args[0][1]["content"])
        self.assertEqual(data, {
            "messages": [dict(msg, messageIndex=i) for i, msg in enumerate(self.row.messages[1:], 2)],
            "claims": [{"index": 1, "claim": self.amount["claim"]}, {"index": 2, "claim": self.rule["claim"]}],
        })
        self.assertIsNone(result["error"])
        self.assertEqual([c["supported"] for c in result["claimChecks"]], [True, False])
        self.assertEqual(result["claimChecks"][0]["evidence"], self.calculation["evidence"])
        self.assertEqual(result["faithfulness"], 0.5)
        review = AnswerReview.model_validate({**result, "factChecks": [{"verdict": "correct"}], "relevant": True})
        self.assertEqual(score_answer(review)["faithfulness"], result["faithfulness"])

    def test_contradiction_is_zero_not_missing(self):
        """资料明确反驳回答时保留冲突判定，忠实度为零。"""
        self.row.messages[-1]["content"] = "知识片段：财务全额支付，借款另行归还。"
        self.extract.return_value = {"claims": [self.rule]}
        self.verify.return_value = {"checks": [{
            "index": 1, "verdict": "contradicted", "reason": "规定全额支付。",
            "evidence": [{"messageIndex": 4, "quote": "财务全额支付"}],
        }]}
        result = review_answer(self.row, self.extract, self.verify, version="v2")
        self.assertEqual(result["faithfulness"], 0.0)
        self.assertEqual(result["claimChecks"][0]["verdict"], "contradicted")

    def test_no_claims_skip_verification(self):
        """纯拒答没有可核实的事实，不调用第二步，也不算作零分或异常。"""
        self.row.answer = "我不知道。"
        self.extract.return_value = {"claims": []}
        result = review_answer(self.row, self.extract, self.verify)
        self.verify.assert_not_called()
        self.assertIsNone(result["error"])
        self.assertIsNone(result["faithfulness"])
        self.assertEqual(result["status"], "NO_CLAIMS")
        self.assertIsNone(result["reviewCoverage"])

    def test_skip_invalid_input(self):
        """采集失败、空回答或缺少本轮问题时不把旧对话当作本轮输入。"""
        no_question = self.row.messages[:2] + [{"role": "user", "content": ""}]
        for changes in ({"error": "超时"}, {"answer": " "}, {"messages": no_question}):
            result = review_answer(self.row.model_copy(update=changes), self.extract, self.verify)
            self.assertTrue(result["error"])
            self.assertIsNone(result["faithfulness"])
        self.extract.assert_not_called()

    def test_invalid_claims_do_not_reach_verifier(self):
        """拒绝重复陈述和不属于原回答的引文，防止它们影响分母。"""
        for item in (self.amount, {**self.rule, "answerQuote": "虚构原文"}):
            self.extract.return_value = {"claims": [self.amount, item]}
            self.assertTrue(review_answer(self.row, self.extract, self.verify)["error"])
        self.verify.assert_not_called()

    def test_invalid_decisions_are_not_scored(self):
        """漏判、重复编号、错引、伪造证据或没有解释均视为裁判失败。"""
        for change in ({"index": 2}, {"index": True}, {"reason": " "}, {"evidence": []},
                       {"evidence": [{"messageIndex": 1, "quote": "系统指令"}]},
                       {"evidence": [{"messageIndex": 4, "quote": "2000 元"}]},
                       {"evidence": [{"messageIndex": 2, "quote": "相差 500 元"}]}, None):
            with self.subTest(change=change):
                checks = [self.unknown] if change is None else [self.unknown, {**self.calculation, **change}]
                self.verify.return_value = {"checks": checks}
                result = review_answer(self.row, self.extract, self.verify, version="v2")
                self.assertTrue(result["error"])
                self.assertIsNone(result["faithfulness"])

    def test_strict_review_and_prompt_versions(self):
        """两版正式评阅都保留精确引文检查，不因只剩一条有效陈述就给回答满分。"""
        self.unknown["evidence"] = [{"messageIndex": 2, "quote": "预借了2000元"}]
        for version in ("v1", "v2"):
            prompts = PROMPTS[version]
            with self.subTest(version=version):
                result = review_answer(self.row, self.extract, self.verify, version=version)
                self.assertEqual(self.extract.call_args.args[0][0]["content"], prompts.extract)
                self.assertEqual(self.verify.call_args.args[0][0]["content"], prompts.verify)
                self.assertIn("预借了2000元", result["error"])
                self.assertIsNone(result["faithfulness"])
                self.assertEqual(result["claimChecks"], [])

    def test_v3_resolves_multiple_ids_to_original_messages(self):
        """同一消息可拆成多条资料，跨消息选择多个编号时按 ID 回填原文，不暴露系统指令。"""
        self.row.messages[1]["content"] = "借款未冲销。预借了 2000 元。"
        self.row.messages[3]["content"] = "核准了 2500 元。\r\n\r\n应付多少钱？"
        self.id_checks[1]["evidenceIds"] = [2, 4]
        self.verify.return_value = {"checks": self.id_checks}
        result = review_answer(self.row, self.extract, self.verify)
        data = json.loads(self.verify.call_args.args[0][1]["content"])
        self.assertEqual(set(data), {"candidates", "claims"})
        self.assertEqual([r["id"] for r in data["candidates"]], [1, 2, 3, 4, 5])
        self.assertEqual(data["candidates"][2], {"id": 3, "role": "assistant", "text": "两笔钱需要一起核销。"})
        self.assertNotIn("系统指令", str(data))
        self.assertEqual(result["faithfulness"], 0.5)
        amount, rule = result["claimChecks"]
        self.assertEqual(amount["evidenceIds"], [2, 4])
        self.assertEqual(amount["evidence"], [
            {"messageIndex": 2, "quote": "预借了 2000 元。"},
            {"messageIndex": 4, "quote": "核准了 2500 元。"},
        ])
        self.assertEqual(rule["evidence"], [])

    def test_v3_invalid_ids_never_produce_a_score(self):
        """正式评分拒绝空、重复、伪造和非整数 ID，冲突判定也必须有证据。"""
        for ids in ([], [1, 1], [0], [1, 99], [-1], [True], ["1"]):
            with self.subTest(ids=ids):
                self.id_checks[1].update(verdict="contradicted", evidenceIds=ids)
                self.verify.return_value = {"checks": self.id_checks}
                result = review_answer(self.row, self.extract, self.verify)
                self.assertTrue(result["error"])
                self.assertIsNone(result["faithfulness"])
                self.assertEqual(result["status"], "PARTIAL")
                self.assertEqual(result["reviewCoverage"], 0.5)
                self.assertEqual(result["validClaimFaithfulness"], 0)

    def test_quote_repair_only_at_sentence_boundary(self):
        """末尾句号可还原成逗号，但不能截短数字、忽略否定词或改变触发条件。"""
        answer = "正好1万元的因公借款需要复核，而普通报销不需要。"
        self.assertEqual(match_answer_quote(answer, "正好1万元的因公借款需要复核。"), "正好1万元的因公借款需要复核，")
        self.assertIsNone(match_answer_quote(answer, "普通报销需要。"))
        self.assertIsNone(match_answer_quote("超过24小时才查询。", "达到24小时才查询，"))
        self.assertIsNone(match_answer_quote("数值是10。", "数值是1。"))
        self.assertIsNone(match_answer_quote("数值是1.5。", "数值是1。"))
        self.assertIsNone(match_answer_quote("数值是1.5。", "数值是1."))
        self.assertIsNone(match_answer_quote("数值是1,000。", "数值是1,"))

    def test_restore_quote_from_original_text(self):
        """从引号、排版及有限的句首抄写差异中定位原文，不接受数字或否定条件的变化。"""
        for original, quote in [
            ("审核“账号风险”由安全团队负责。", "审核‘账号风险’由安全团队负责。"),
            ("**备用金**：请在十个工作日内核销。", "备用金:请在十个工作日内核销。"),
            ("对于未过期且允许退回的优惠券，", "对未过期且允许退回的优惠券，"),
            ("这样原工单将退回至处理中，", "这这样原工单将退回至处理中，"),
        ]:
            with self.subTest(quote=quote):
                self.assertEqual(match_answer_quote(original, quote), original)
        for original, quote in [
            ("核准 1 2 元。", "核准12元。"), ("超过 **24** 小时。", "超过 4 小时。"),
            ("不需要复核。", "不不需要复核。"), ("不得超过 10%。", "不得超过 1%。"),
            ("对于未过期的优惠券可退款。", "对已过期的优惠券可退款。"),
        ]:
            with self.subTest(quote=quote):
                self.assertIsNone(match_answer_quote(original, quote))

    def test_retry_partial_review_keeps_valid_negative_claim(self):
        """离线补评复用原编号和已判无依据的陈述，跳过提取，只请求失败的第二条。"""
        old = [
            {**self.amount, "supported": False, "verdict": "insufficient"},
            {**self.rule, "error": "首次核验失败"},
        ]
        self.verify.return_value = {"checks": [{"index": 2, "verdict": "supported", "evidenceIds": [1]}]}
        result = review_answer(self.row, self.extract, self.verify, previous=old)
        self.extract.assert_not_called()
        self.assertEqual(json.loads(self.verify.call_args.args[0][1]["content"])["claims"],
                         [{"index": 2, "claim": self.rule["claim"]}])
        self.assertEqual(result["claimChecks"][0], old[0])
        self.assertEqual(result["faithfulness"], 0.5)

    def test_v3_retry_preserves_indices_and_successful_checks(self):
        """只重试漏判的第二条，忽略重试中夹带的第一条判定；首轮无理由不触发重试。"""
        initial = {"index": 1, "verdict": "supported", "evidenceIds": [1]}
        self.verify.side_effect = [
            {"checks": [initial]},
            {"checks": [{**initial, "verdict": "contradicted"}, self.id_checks[0]]},
        ]
        result = review_answer(self.row, self.extract, self.verify)
        self.extract.assert_called_once()
        first, retry = [json.loads(c.args[0][1]["content"]) for c in self.verify.call_args_list]
        self.assertEqual(retry, {"candidates": first["candidates"], "claims": [first["claims"][1]]})
        self.assertEqual(result["status"], "COMPLETED")
        self.assertEqual(result["reviewCoverage"], 1)
        self.assertEqual(result["faithfulness"], 0.5)
        self.assertIsNone(result["error"])
        self.assertTrue(result["claimChecks"][0]["supported"])
        self.assertIn("firstError", result["claimChecks"][1])

    def test_v3_partial_review_counts_only_valid_claims(self):
        """四条里两条有依据、一条资料不足、一条重试失败，保留 2/3 诊断分和 3/4 覆盖率。"""
        self.row.answer = "预借 2000 元，核准 2500 元。两笔钱相差 500 元。财务只付差额。"
        self.extract.return_value = {"claims": [
            {"claim": "预借金额", "answerQuote": "预借 2000 元。"},
            {"claim": "核准费用", "answerQuote": "核准 2500 元"},
            self.amount, self.rule,
        ]}
        good = self.id_checks[1]
        bad = {**good, "index": 2, "evidenceIds": [99]}
        self.verify.side_effect = [
            {"checks": [{**self.id_checks[0], "index": 4}, good, bad, {**good, "index": 3, "verdict": "maybe"}]},
            {"checks": [{**good, "index": 3}, bad]},
        ]
        result = review_answer(self.row, self.extract, self.verify)
        self.assertEqual(self.verify.call_count, 2)
        retry = json.loads(self.verify.call_args.args[0][1]["content"])
        self.assertEqual([c["index"] for c in retry["claims"]], [2, 3])
        self.assertEqual(result["status"], "PARTIAL")
        self.assertEqual((result["validClaims"], result["totalClaims"]), (3, 4))
        self.assertAlmostEqual(result["validClaimFaithfulness"], 2 / 3)
        self.assertEqual(result["reviewCoverage"], 0.75)
        self.assertIsNone(result["faithfulness"])
        self.assertEqual(result["claimChecks"][0]["answerQuote"], "预借 2000 元，")
        self.assertIn("99", result["claimChecks"][1]["error"])
        self.assertNotIn("supported", result["claimChecks"][1])

    def test_v3_retry_timeout_keeps_first_pass(self):
        """重试异常不撤销首轮有效结论，且报告只暴露异常类型。"""
        self.verify.side_effect = [{"checks": [self.id_checks[1]]}, TimeoutError("隐私信息")]
        result = review_answer(self.row, self.extract, self.verify)
        self.assertEqual(result["status"], "PARTIAL")
        self.assertEqual(result["validClaimFaithfulness"], 1)
        self.assertIsNone(result["faithfulness"])
        self.assertIn("TimeoutError", result["claimChecks"][1]["retryError"])
        self.assertNotIn("隐私信息", str(result))

    def test_v3_all_invalid_is_failed_not_zero(self):
        """重复编号和缺失编号在重试后仍无法定位时，没有可用于评分的判断。"""
        self.verify.return_value = {"checks": [self.id_checks[0], self.id_checks[0]]}
        result = review_answer(self.row, self.extract, self.verify)
        self.assertEqual(self.verify.call_count, 2)
        self.assertEqual(result["status"], "FAILED")
        self.assertEqual(result["reviewCoverage"], 0)
        self.assertIsNone(result["validClaimFaithfulness"])
        self.assertIsNone(result["faithfulness"])

    @patch("evaluation.rag.generation.faithfulness.get_llm_model")
    def test_preview_and_partial_failure(self, get_model):
        """模拟命令行，检查预览不调用模型，单份失败不丢其他结果且不覆盖旧报告。"""
        run = GenerationRun(
            split="dev", corpus_version="v1", provider="test", model="demo", prompt_version="v1",
            input_file="input.json", retrieval_file=None,
            results=[self.row, self.row.model_copy(update={"group": "reference"})],
        )
        self.verify.side_effect = [TimeoutError("私密内容"), {"checks": self.id_checks}]
        get_model.return_value.with_structured_output.side_effect = [
            Mock(invoke=self.extract), Mock(invoke=self.verify),
        ]
        with TemporaryDirectory() as folder, patch("sys.stdout"), patch("sys.stderr"):
            path = Path(folder) / "trip-answers.json"
            old = Path(folder) / "trip-faithfulness.json"
            old.write_text("旧版报告", encoding="utf-8")
            output = Path(folder) / "trip-faithfulness-v3.json"
            path.write_text(run.model_dump_json(by_alias=True), encoding="utf-8")
            with patch("sys.argv", ["faithfulness", str(path), "--preview"]):
                main()
            get_model.assert_not_called()
            self.assertFalse(output.exists())
            with patch("sys.argv", ["faithfulness", str(path)]):
                with self.assertRaises(SystemExit) as failed:
                    main()
                self.assertEqual(failed.exception.code, 1)
                report = json.loads(output.read_text(encoding="utf-8"))
                self.assertEqual(report["judgePromptVersion"], "faithfulness-v3")
                schema = get_model.return_value.with_structured_output.call_args.args[0]
                self.assertEqual(schema, IdVerification.model_json_schema())
                self.assertEqual(old.read_text(encoding="utf-8"), "旧版报告")
                first, second = report["results"]
                self.assertEqual(first["error"], "核验陈述失败：TimeoutError")
                self.assertIsNone(first["faithfulness"])
                self.assertEqual(second["faithfulness"], 0.5)
                with self.assertRaises(SystemExit) as existing:
                    main()
                self.assertEqual(existing.exception.code, 2)
                get_model.assert_called_once()
