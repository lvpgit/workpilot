"""离线检查新旧裁判使用的标准、校准样本、核验协议和可比题目。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from app.agent import llm_client
from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.experiments import judge_regression
from evaluation.rag.generation import faithfulness, judge, report


class JudgeRegressionTest(TestCase):
    """用受控回答验证评分口径，不依赖真实裁判或数据库。"""

    def setUp(self):
        """索引开发集题目，让各测试直接使用仓库中的评分标注。"""
        dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
        self.cases = {case.id: case for case in dataset.cases}

    def test_rubric_only_changes_new_judge(self):
        """新版仅要求回答用户问到的内容，原始检索标注和旧版评分要求不变。"""
        case = self.cases["handoff-sla"]
        old = judge.build_fact_messages(case, "同一回答")
        new = judge.build_fact_messages(case, "同一回答", version="v3")
        self.assertEqual(len(json.loads(old[1]["content"])["requiredFacts"]), 3)
        self.assertEqual(len(json.loads(new[1]["content"])["requiredFacts"]), 2)
        self.assertEqual(len(case.gold.required_facts), 3)

        case = self.cases["return-delivered-stuck"]
        messages = judge.build_fact_messages(case, "回答", version="v3")
        facts = json.loads(messages[1]["content"])["requiredFacts"]
        self.assertEqual(facts, [{"index": 1, "fact": case.gold.required_facts[1].fact}])
        self.assertNotIn("supplementary", messages[1]["content"])

    def test_grade_with_new_criterion_but_keep_retrieval_key(self):
        """新版判断记录作答要求，同时保留原始要点供检索报告关联。"""
        case = self.cases["advance-vs-expense-at-10000"]
        invoke = Mock(return_value={"checks": [
            {"index": i, "answerQuote": "仅借款要复核", "verdict": "correct", "reason": "两笔业务结论明确"}
            for i in (1, 2)
        ]})
        checks = judge.judge_facts(case, "仅借款要复核", invoke, version="v3")
        message = json.loads(invoke.call_args.args[0][1]["content"])
        self.assertEqual(checks[1]["fact"], case.gold.required_facts[1].fact)
        self.assertEqual(checks[1]["answerCriterion"], message["requiredFacts"][1]["fact"])

    def test_v4_retries_only_unknown_evidence(self):
        """新版忠实度继续使用证据编号，局部重试不覆盖首次已获有效判断的陈述。"""
        claims = [faithfulness.Claim(claim=x, answer_quote=x) for x in ("甲", "乙")]
        sources = [{"messageIndex": 1, "role": "user", "content": "甲。乙。"}]
        verify = Mock(side_effect=[
            {"checks": [
                {"index": 1, "verdict": "supported", "evidenceIds": [1], "reason": "有甲"},
                {"index": 2, "verdict": "supported", "evidenceIds": [99], "reason": "编号无效"},
            ]},
            {"checks": [{"index": 2, "verdict": "supported", "evidenceIds": [2], "reason": "有乙"}]},
        ])
        result = faithfulness.verify_claims(claims, sources, verify, version="v4", retry_invalid=True)
        self.assertEqual(result[1]["evidence"][0]["quote"], "乙。")
        retry = json.loads(verify.call_args.args[0][1]["content"])
        self.assertEqual(retry["claims"], [{"index": 2, "claim": "乙"}])

    def test_compare_only_shared_criteria_and_valid_metrics(self):
        """排除任一组失败、标准不同或单项无分的记录，避免不同分母造成虚假变化。"""
        before = {"results": [
            {"caseId": case, "group": group, "answer": "固定回答", "factChecks": [{"fact": "原要点"}],
             "scores": dict.fromkeys(report.METRIC_NAMES, 1)}
            for case in ("same", "changed", "failed") for group in ("reference", "retrieved")
        ]}
        after = json.loads(json.dumps(before))
        after["results"][0]["scores"]["faithfulness"] = None
        after["results"][2]["factChecks"][0]["answerCriterion"] = "新要求"
        after["results"][5]["scores"] = None
        lines = report.compare_reports(before, after)
        self.assertIn("同口径比较 1 题", lines[0])
        self.assertFalse(any("标准组 忠实度" in line for line in lines))
        self.assertTrue(any("实际检索组 忠实度（1 题）" in line for line in lines))

    @patch("evaluation.rag.experiments.judge_regression.get_llm_model")
    def test_preview_is_offline(self, model):
        """检查整份预标样本和两版评分口径，预览不写文件也不初始化模型。"""
        with TemporaryDirectory() as root, patch("builtins.print"):
            output = Path(root) / "reports"
            judge_regression.main(["--preview", "--output-dir", str(output)])
            model.assert_not_called()
            self.assertFalse(output.exists())

    @patch("app.agent.llm_client.init_chat_model")
    def test_judge_model_does_not_replace_agent(self, init_model):
        """在同一进程分别获取业务和校准客户端，验证型号独立且复用原网关。"""
        llm_client.get_llm_model.cache_clear()
        self.addCleanup(llm_client.get_llm_model.cache_clear)
        init_model.side_effect = [object(), object()]
        agent = llm_client.get_llm_model()
        judge_client = llm_client.get_llm_model(model=judge_regression.DEFAULT_JUDGE_MODEL)
        self.assertIsNot(agent, judge_client)
        self.assertIs(llm_client.get_llm_model(), agent)
        first, second = init_model.call_args_list
        self.assertEqual(first.kwargs["model"], config.llm_model)
        self.assertEqual(second.kwargs["model"], "deepseek-v4.1-flash-1017")
        self.assertEqual(first.kwargs["base_url"], second.kwargs["base_url"])

    @patch("evaluation.rag.experiments.judge_regression.get_llm_model")
    def test_calibration_separates_results_and_hides_labels(self, get_model):
        """以固定判断模拟裁判，核对两份报告、调用次数和发送给模型的数据。"""
        samples = judge_regression.RegressionSet.model_validate_json(judge_regression.SAMPLES.read_bytes())
        invoke = get_model.return_value.with_structured_output.return_value.invoke
        # 所有要点判漏答，所有陈述判资料不足，确认程序确实比较标签而非复制预期。
        def respond(messages):
            """从裁判请求中读取待评编号，返回符合对应协议的模拟结果。"""
            data = json.loads(messages[1]["content"])
            self.assertNotIn("expected", data)
            if "requiredFacts" in data:
                return {"checks": [
                    {"index": f["index"], "answerQuote": "", "verdict": "missing", "reason": "未回答"}
                    for f in data["requiredFacts"]
                ]}
            if "claims" in data:
                self.assertTrue(all(set(c) == {"index", "claim"} for c in data["claims"]))
                return {"checks": [
                    {"index": c["index"], "verdict": "insufficient", "reason": "依据不足", "evidenceIds": []}
                    for c in data["claims"]
                ]}
            return {"claims": []}

        invoke.side_effect = respond
        with TemporaryDirectory() as root, patch("builtins.print"), patch.object(judge_regression, "CALIBRATION_DIR", Path(root)):
            output = Path(root) / "regression-deepseek-v4.1-flash-1017"
            judge_regression.main([])
            get_model.assert_called_once_with(model="deepseek-v4.1-flash-1017")
            self.assertEqual(invoke.call_count, 2 * (len(samples.facts) + 2 * len(samples.faithfulness)))
            for facts, faith in judge_regression.VERSIONS:
                data = json.loads((output / f"facts-{facts}-faithfulness-{faith}.json").read_bytes())
                self.assertEqual(data["judgeModel"], "deepseek-v4.1-flash-1017")
                self.assertLess(data["facts"]["matched"], data["facts"]["total"])
                self.assertEqual(data["faithfulness"]["extraction"]["aligned"], 0)
            judge_regression.main(["--model", "test/another-judge"])
            custom = Path(root) / "regression-test-another-judge" / "facts-v3-faithfulness-v4.json"
            self.assertEqual(json.loads(custom.read_bytes())["judgeModel"], "test/another-judge")
            get_model.assert_called_with(model="test/another-judge")
