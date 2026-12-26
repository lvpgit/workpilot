"""不访问外部服务，验证路由评测的标注、输入隔离和统计口径。"""

from unittest import TestCase
from unittest.mock import patch

from pydantic import ValidationError

from app.agent.nodes import SourceRouteDecision
from app.config import config
from evaluation.rag.experiments.routing import (
    DEFAULT_DATASET, REWRITE_PROBE_INSTRUCTIONS, Prediction, ProbeDecision, Record,
    RouteCase, RouteGold, RouteInput, RoutingDataset, binary_report, build_report,
    compare_rewrite_probes, predict,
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
        """拒绝无证据复用、旧工具路由、无关改写标注和重复题号。"""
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

    @patch("app.agent.nodes.get_llm_model")
    def test_ambiguous_intents_do_not_short_circuit(self, model):
        """制度与图片、工单查询发生冲突时不抢答，单纯找图和查工单仍可走规则。"""
        for question in (
            "请根据之前发的截图和差旅规定核对报销金额。",
            "上次上传的截图中 VPN 访问失败，应该怎么办？",
            "按公司规范，工单处理有哪些前置条件？",
            "把工单 42 的状态改成已解决。",
        ):
            with self.subTest(question=question):
                self.assertIsNone(predict(RouteInput(question=question), "rules"))
        self.assertEqual(predict(RouteInput(question="之前上传的截图里有什么？"), "rules").route, "multimodal")
        self.assertEqual(predict(RouteInput(question="查一下最近的工单"), "rules").route, "direct")
        model.assert_not_called()

    @patch("app.agent.nodes.get_llm_model")
    def test_mixed_question_reaches_router(self, model):
        """双路题在完整评测中由模型选来源，而不是由规则先后顺序决定。"""
        invoke = model.return_value.with_structured_output.return_value.invoke
        invoke.return_value = SourceRouteDecision(
            knowledge="search", visual_query="之前的截图", reason="读取图片并对照制度"
        )
        for case in self.cases.values():
            if case.gold.route == "both":
                with self.subTest(case=case.id):
                    result = predict(case.input, "baseline")
                    self.assertEqual((result.origin, result.route, result.should_retrieve), ("llm", "both", True))

    @patch.object(config, "rag_context_reuse_enabled", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_recent_evidence_reaches_router_even_for_policy_keywords(self, model):
        """同一个制度问题需要将不同片段交给模型判断，不能凭关键词强制重新检索。"""
        invoke = model.return_value.with_structured_output.return_value.invoke
        for case_id, knowledge in (("reuse-refund", "reuse_recent"), ("insufficient-refund", "search")):
            item = self.cases[case_id].input
            self.assertIsNone(predict(item, "rules"))
            invoke.return_value = SourceRouteDecision(
                knowledge=knowledge, reason="检查片段是否包含下一步操作"
            )
            route = "rag" if knowledge == "search" else "reuse_recent"
            prediction = predict(item, "baseline")
            self.assertEqual((prediction.origin, prediction.route), ("llm", route))
            self.assertIn(item.recent_knowledge[0].content, invoke.call_args.args[0][-1]["content"])
        self.assertEqual(invoke.call_count, 2)

    @patch.object(config, "rag_context_reuse_enabled", False)
    @patch("app.agent.nodes.get_llm_model")
    def test_disabled_reuse_hides_old_evidence(self, model):
        """关闭复用后，只有旧版离线规则可以直接命中，线上模型不应看到旧片段。"""
        item = self.cases["reuse-refund"].input
        self.assertEqual("rule", predict(item, "rules").origin)
        model.assert_not_called()
        invoke = model.return_value.with_structured_output.return_value.invoke
        invoke.return_value = SourceRouteDecision(knowledge="search", reason="查制度")
        prediction = predict(item, "baseline")
        self.assertEqual(("llm", "rag"), (prediction.origin, prediction.route))
        self.assertNotIn(item.recent_knowledge[0].content, invoke.call_args.args[0][-1]["content"])

    @patch.object(config, "rag_context_reuse_enabled", True)
    @patch("app.agent.nodes.get_llm_model")
    def test_history_and_evidence_without_labels(self, model):
        """基线使用线上结构，模型只看到输入，不会看到答案或含有类别的 ID。"""
        case = self.cases["reuse-export"]
        structured = model.return_value.with_structured_output
        invoke = structured.return_value.invoke
        invoke.return_value = SourceRouteDecision(
            knowledge="reuse_recent", reason="已有保存期限"
        )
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
        """模型选复用却无片段时改查库；路由异常单独标记，不猜测资料来源。"""
        invoke = model.return_value.with_structured_output.return_value.invoke
        invoke.return_value = SourceRouteDecision(knowledge="reuse_recent", reason="复用")
        item = RouteInput(question="公司会议室怎么预订？")
        result = predict(item, "baseline")
        self.assertEqual((result.raw_route, result.route, result.origin), ("reuse_recent", "rag", "llm"))
        invoke.side_effect = TimeoutError()
        with self.assertLogs("app.agent.nodes", level="ERROR"):
            result = predict(item, "baseline")
        self.assertEqual((result.raw_route, result.route, result.origin), (None, "direct", "fallback"))
        self.assertFalse(result.should_retrieve)

    @patch("app.agent.nodes.get_llm_model")
    def test_probe_coverage_and_binary_metrics(self, model):
        """双路错分成知识库仍算查库命中；规则未判断改写时不应计为负例。"""
        structured = model.return_value.with_structured_output
        structured.return_value.invoke.return_value = ProbeDecision(
            knowledge="search", reason="查库", should_rewrite=True
        )
        case = self.cases["insufficient-export"]
        result = predict(case.input, "probe")
        structured.assert_called_once_with(ProbeDecision)
        structured.return_value.invoke.assert_called_once()
        rule = predict(RouteInput(question="退款超过 24 小时还没完成时应该先做什么？"), "rules")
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

    @patch("app.agent.nodes.get_llm_model")
    def test_probe_v2_only_extends_system_prompt(self, model):
        """仅新版实验增加系统指令；两版模型看到相同输入，且每题只调用一次。"""
        item = self.cases["trip-balance"].input
        structured = model.return_value.with_structured_output
        invoke = structured.return_value.invoke
        invoke.side_effect = [
            SourceRouteDecision(knowledge="search", reason="查制度"),
            ProbeDecision(knowledge="search", reason="查制度", should_rewrite=False),
            ProbeDecision(knowledge="search", reason="查制度", should_rewrite=True),
        ]
        results = [predict(item, mode) for mode in ("baseline", "probe", "probe-v2")]
        self.assertEqual([result.should_rewrite for result in results], [None, False, True])
        self.assertEqual([call.args[0] for call in structured.call_args_list],
                         [SourceRouteDecision, ProbeDecision, ProbeDecision])
        baseline, old, new = [call.args[0] for call in invoke.call_args_list]
        self.assertEqual(baseline, old)
        self.assertNotIn(REWRITE_PROBE_INSTRUCTIONS, old[0]["content"])
        self.assertEqual(new[0]["content"], old[0]["content"] + "\n\n" + REWRITE_PROBE_INSTRUCTIONS)
        self.assertEqual(new[1:], old[1:])

    @patch("app.agent.nodes.get_llm_model")
    def test_operation_dataset_only_scores_retrieval(self, model):
        """用模型桩 model 验证业务问题只评检索选择，不传工具目录，无返回值。"""
        path = DEFAULT_DATASET.with_name("dev-routing-actions.json")
        suite = RoutingDataset.model_validate_json(path.read_text(encoding="utf-8"))
        case = next(case for case in suite.cases if case.id == "ticket-and-policy")
        invoke = model.return_value.with_structured_output.return_value.invoke
        invoke.return_value = SourceRouteDecision(knowledge="search", reason="需查制度")
        prediction = predict(case.input, "baseline")
        self.assertNotIn("search_tickets", invoke.call_args.args[0][0]["content"])
        record = Record(id=case.id, question=case.input.question, expected=case.gold, actual=prediction)
        report = build_report([record], "baseline")
        self.assertIn("准确率 100.0%", report)
        self.assertNotIn("工具建议", report)
        self.assertNotIn("toolHint", prediction.model_dump(by_alias=True))

        # 连续补充标题、描述的样例必须把前两轮用户信息交给路由，不能只传最后一句。
        followup = next(case for case in suite.cases if case.id == "ticket-repeat-title")
        invoke.return_value = SourceRouteDecision(knowledge="none", reason="补充参数")
        self.assertEqual("direct", predict(followup.input, "baseline").route)
        prompt = invoke.call_args.args[0][1]["content"]
        self.assertIn("帮我创建一个测试2026-12-26-v1的工单", prompt)
        self.assertIn("工单描述：测试，URGENT", prompt)
        self.assertIn(followup.input.question, prompt)

    def test_probe_comparison_matches_ids_and_excludes_unjudged_cases(self):
        """用交集比较新旧判断和历史基线，不把漏查、缺失预测或标注变化当成收益。"""
        cases = [self.cases[key] for key in ("trip-balance", "unknown-rule", "leave-early", "paid-pending")]
        dataset = RoutingDataset(cases=cases)

        def record(case, rewrite):
            """按题目和模拟预测生成记录，None 代表路由跳过文本检索。"""
            actual = Prediction(
                origin="llm", raw_route=case.gold.route, route="direct" if rewrite is None else "rag",
                should_retrieve=rewrite is not None, reason="测试", should_rewrite=rewrite,
            )
            return Record(id=case.id, question=case.input.question, expected=case.gold, actual=actual)

        old = [record(case, value) for case, value in zip(cases, [False, False, None, True])]
        new = [record(case, value) for case, value in zip(cases, [True, True, True, None])]
        report = compare_rewrite_probes(dataset, old[::-1], new)
        self.assertIn("共同有效 2 题，其中应改写 1 题", report)
        self.assertIn("旧版字段说明：TP=0，FN=1，FP=0，TN=1", report)
        self.assertIn("新版系统指令：TP=1，FN=0，FP=1，TN=0", report)
        self.assertIn("有历史就改写：TP=1，FN=0，FP=0，TN=1", report)
        old[0].question = "已修改原话"
        self.assertIn("已跳过跨版本对比", compare_rewrite_probes(dataset, old, new))
