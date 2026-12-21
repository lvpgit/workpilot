"""不访问外部服务，验证路由评测的标注、输入隔离和统计口径。"""

from unittest import TestCase
from unittest.mock import patch

from pydantic import ValidationError

from app.agent.nodes import SourceRouteDecision
from app.config import config
from evaluation.rag.routing import (
    DEFAULT_DATASET, ProbeDecision, Record, RouteCase, RouteGold, RouteInput,
    RoutingDataset, binary_report, build_report, predict,
)


class RoutingTest(TestCase):
    """用真实规则和模拟的结构化响应验证路由评测，不执行后续图节点。"""

    @classmethod
    def setUpClass(cls):
        """按 ID 索引开发集，便于选择成对的追问题。"""
        dataset = RoutingDataset.model_validate_json(DEFAULT_DATASET.read_text(encoding="utf-8"))
        cls.cases = {case.id: case for case in dataset.cases}

    def test_reuse_pairs(self):
        """复用对照组只能更换证据，不能同时改变问题或历史。"""
        pairs = [c for c in self.cases.values() if c.gold.route == "reuse_recent"]
        self.assertEqual(len(pairs), 8)
        for case in pairs:
            other = self.cases[case.id.replace("reuse-", "insufficient-")]
            self.assertEqual(other.gold.route, "rag")
            self.assertEqual(case.input.question, other.input.question)
            self.assertEqual(case.input.history, other.input.history)
            self.assertNotEqual(case.input.recent_knowledge, other.input.recent_knowledge)

    def test_invalid_gold(self):
        """拒绝无证据复用、缺失工具名、无关改写标注和重复题号。"""
        for gold in [{"route": "reuse_recent"}, {"route": "tool"}, {"route": "direct", "shouldRewrite": False}]:
            with self.assertRaises(ValidationError):
                RouteCase.model_validate({"id": "x", "input": {"question": "你好"}, "gold": gold})
        case = self.cases["reuse-export"]
        with self.assertRaises(ValidationError):
            RoutingDataset(cases=[case, case])

    @patch("app.agent.nodes.get_llm_model")
    def test_rules_only(self, model):
        """未命中时跳过评分，不调用模型，也不把缺失的预测当成 direct。"""
        self.assertIsNone(predict(RouteInput(question="你好"), "rules"))
        self.assertEqual(predict(RouteInput(question="请查一下我最近提交的工单。"), "rules").origin, "rule")
        model.assert_not_called()
        skipped = Record(id="x", question="你好", expected=RouteGold(route="direct"), actual=None)
        self.assertIn("覆盖 0/1", build_report([skipped], "rules"))

    @patch.object(config, "rag_context_reuse_enabled", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_history_and_evidence_without_labels(self, model):
        """基线使用线上结构，模型只看到输入，不会看到答案或含有类别的 ID。"""
        case = self.cases["reuse-export"]
        structured = model.return_value.with_structured_output
        invoke = structured.return_value.invoke
        invoke.return_value = SourceRouteDecision(route="reuse_recent", reason="已有保存期限")
        result = predict(case.input, "baseline")
        structured.assert_called_once_with(SourceRouteDecision)
        prompt = invoke.call_args.args[0][-1]["content"]
        self.assertIn(case.input.history[0].user_message, prompt)
        self.assertIn(case.input.recent_knowledge[0].content, prompt)
        self.assertNotIn(case.id, prompt)
        self.assertNotIn("reuse_recent", prompt)
        self.assertEqual(result.route, "reuse_recent")
        self.assertFalse(result.should_retrieve)

    @patch("app.agent.nodes.get_llm_model")
    def test_effective_route_and_fallback(self, model):
        """模型选复用却无片段时改查库；异常回退也查库，但必须单独标明来源。"""
        invoke = model.return_value.with_structured_output.return_value.invoke
        invoke.return_value = SourceRouteDecision(route="reuse_recent", reason="复用")
        item = RouteInput(question="公司会议室怎么预订？")
        result = predict(item, "baseline")
        self.assertEqual((result.raw_route, result.route, result.origin), ("reuse_recent", "rag", "llm"))
        invoke.side_effect = TimeoutError()
        with self.assertLogs("app.agent.nodes", level="ERROR"):
            result = predict(item, "baseline")
        self.assertEqual((result.raw_route, result.route, result.origin), (None, "rag", "fallback"))

    @patch("app.agent.nodes.get_llm_model")
    def test_probe_coverage_and_binary_metrics(self, model):
        """双路错分成知识库仍算查库命中；规则未判断改写时不应计为负例。"""
        structured = model.return_value.with_structured_output
        structured.return_value.invoke.return_value = ProbeDecision(route="rag", reason="查库", should_rewrite=True)
        case = self.cases["insufficient-export"]
        result = predict(case.input, "probe")
        structured.assert_called_once_with(ProbeDecision)
        structured.return_value.invoke.assert_called_once()
        rule = predict(RouteInput(question="退款超过 24 小时还没完成时应该先做什么？"), "probe")
        model.assert_called_once()
        records = [
            Record(id="a", question="提问", expected=RouteGold(route="both", should_rewrite=True), actual=result),
            Record(id="b", question="退款", expected=RouteGold(route="rag", should_rewrite=False), actual=rule),
        ]
        report = build_report(records, "probe")
        self.assertIn("准确率 50.0%", report)
        self.assertIn("TP=2，FN=0，FP=0，TN=0", report)
        self.assertIn("有效判断 1/2", report)
        self.assertIn("TP=1，FN=0，FP=0，TN=0", report)
        self.assertIn("TP=1，FN=2，FP=1，TN=1", binary_report(
            [True, True, True, False, False], [True, False, False, True, False],
        ))
