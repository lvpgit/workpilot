"""离线验证单轮和多轮改写只使用可见输入，并能与原话检索公平对比。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, call, patch

from app.config import config
from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.retrieval.evaluator import evaluate_run
from evaluation.rag.experiments.query_rewrite import collect_runs, main, select_rewrite_cases
from evaluation.rag.retrieval.runner import RetrievalRun


class QueryRewriteTest(TestCase):
    """用账号追问和可控排名检查实际改写提示、前后评分与异常处理。"""

    def setUp(self):
        """保留真实改写提示和指标计算，替换外部模型、数据库和检索调用。"""
        self.path = DATASETS_DIR / "dev.json"
        self.dataset = select_rewrite_cases(load_dataset(self.path), followups_only=True)
        self.question = self.dataset.cases[0].input.question
        self.enterContext(patch.object(config, "rag_query_rewrite_enabled", True))
        llm = self.enterContext(patch("app.agent.nodes.get_llm_model"))
        self.invoke = llm.return_value.with_structured_output.return_value.invoke
        self.dense = self.enterContext(patch("app.rag.embedding_client.embed_text", return_value=[1.0]))
        self.sparse = self.enterContext(patch("app.rag.embedding_client.embed_sparse_text"))
        self.search = self.enterContext(patch("app.rag.vector_store.search_hybrid_chunks", return_value=[]))
        self.rerank = self.enterContext(patch("app.rag.reranker.rerank_knowledge_with_model", return_value=[]))

    def test_prompt_selection_on_regression_cases(self):
        """用旧版易丢信息的三道题核对提示词分流和模型可见输入，不用模拟输出判断改写质量。"""
        dataset = load_dataset(DATASETS_DIR / "dev-query-rewrite.json")
        by_id = {case.id: case for case in dataset.cases}
        cases = [
            by_id["rewrite-refund-finance-threshold"],
            by_id["follow-up-trip-difference"],
            by_id["rewrite-return-vs-cancel-coupon"],
        ]
        self.invoke.side_effect = [Mock(query=case.input.question) for case in cases]
        with patch("builtins.print"):
            collect_runs(dataset.model_copy(update={"cases": cases}))

        single, amounts, comparison = [item.args[0] for item in self.invoke.call_args_list]
        self.assertNotEqual(single[0], amounts[0])
        self.assertEqual(amounts[0], comparison[0])
        self.assertEqual(single[1]["content"], cases[0].input.question)
        self.assertIn("一笔退款", single[1]["content"])
        for term in ("出差", "2000 元", "2500 元", cases[1].input.question):
            self.assertIn(term, amounts[1]["content"])
        for term in ("普通优惠券", "取消整个订单", "只退订单里的一个商品", cases[2].input.question):
            self.assertIn(term, comparison[1]["content"])
        self.assertNotIn(cases[1].gold.reference_answer, amounts[1]["content"])

    def test_pair_and_replay(self):
        """只改检索词即可找回证据，保存的两组排名都能用同一份追问子集离线复评。"""
        rewritten = "账号存在风险被限制登录，由哪个团队审核？"
        self.invoke.return_value = Mock(query=rewritten)
        evidence = self.dataset.evidence["risk-review"]
        target = KnowledgeContextItem(
            chunk_id=2, file_name=evidence.document, section_title=evidence.section, content=evidence.quote,
        )
        other = KnowledgeContextItem(chunk_id=1, content="无关片段")
        self.search.side_effect = [[other], [other, target]]
        self.rerank.side_effect = [[other], [target, other]]
        corpus = [other, target]
        with (
            TemporaryDirectory() as tmp,
            patch("sys.argv", ["query_rewrite", str(self.path), "--followups-only", "--output-dir", tmp]),
            patch("evaluation.rag.core.corpus.load_corpus", return_value=corpus),
            patch("builtins.print"),
        ):
            main()
            dataset = load_dataset(Path(tmp, "cases.json"))
            original = RetrievalRun.model_validate_json(Path(tmp, "original.json").read_bytes())
            after = RetrievalRun.model_validate_json(Path(tmp, "rewritten.json").read_bytes())
            report = Path(tmp, "comparison.md").read_text(encoding="utf-8")

        self.assertEqual([case.id for case in dataset.cases], ["risk-follow-up"])
        prompt = self.invoke.call_args.args[0][1]["content"]
        self.assertIn("页面提示账号存在风险", prompt)
        self.assertIn("这类限制需要人工审核", prompt)
        self.assertIn(self.question, prompt)
        self.assertNotIn("信息安全团队", prompt)
        self.assertEqual(self.dense.call_args_list, [call(self.question), call(rewritten)])
        self.assertEqual(self.sparse.call_args_list, self.dense.call_args_list)
        self.assertEqual([c.args[2] for c in self.search.call_args_list], [10, 10])
        self.assertEqual([c.args[0] for c in self.rerank.call_args_list], [self.question, rewritten])
        self.assertEqual(after.results[0].query, self.question)
        self.assertEqual(after.results[0].retrieval_query, rewritten)
        self.assertIsNotNone(after.results[0].rewrite_ms)
        for run, expected in [(original, 0.0), (after, 1.0)]:
            score = evaluate_run(dataset, run, corpus)
            self.assertEqual(score.stages["final"].averages["EvidenceCoverage"], expected)
        self.assertIn("最终@3 证据覆盖率：0.0% → 100.0%", report)

    def test_unchanged_reuses_ranking(self):
        """模型按原样返回问题时，只查一次库，不给原话记录附加改写耗时。"""
        self.invoke.return_value = Mock(query=self.question)
        original, rewritten = collect_runs(self.dataset)
        self.search.assert_called_once()
        self.assertIsNone(original.results[0].rewrite_ms)
        self.assertEqual(rewritten.results[0].retrieval_query, self.question)
        self.assertEqual(original.results[0].final_ranking, rewritten.results[0].final_ranking)

    def test_failed_rewrite_stops_experiment(self):
        """无效输出不允许作为正常的原话检索进入评测。"""
        self.invoke.return_value = Mock(query=" ")
        with self.assertRaisesRegex(RuntimeError, "risk-follow-up"):
            collect_runs(self.dataset)
        self.search.assert_not_called()

    def test_disabled_rewrite(self):
        """关闭改写时拒绝运行，避免得出改写没有贡献的错误结论。"""
        with patch.object(config, "rag_query_rewrite_enabled", False):
            with self.assertRaisesRegex(ValueError, "RAG_QUERY_REWRITE_ENABLED"):
                collect_runs(self.dataset)
        self.invoke.assert_not_called()

    def test_no_followups(self):
        """题集中没有可评分追问时提示更换题集。"""
        dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        self.assertTrue(select_rewrite_cases(dataset).cases)
        with self.assertRaisesRegex(ValueError, "带历史"):
            select_rewrite_cases(dataset, followups_only=True)

    def test_mixed_experiment(self):
        """混合题集复用已有排名模拟中间组，单轮退化与多轮提升不能互相掩盖。"""
        dataset = select_rewrite_cases(load_dataset(self.path))
        self.assertEqual(len(dataset.cases), 3)
        corpus = [
            KnowledgeContextItem(chunk_id=i, file_name=item.document, section_title=item.section, content=item.quote)
            for i, item in enumerate(dataset.evidence.values(), 1)
        ]
        risk = next(item for item in corpus if item.content == dataset.evidence["risk-review"].quote)
        # 第一题改写后丢失证据，第二题保留原话，第三题依赖历史找回证据。
        self.invoke.side_effect = [
            Mock(query="登录时长"), Mock(query=dataset.cases[1].input.question), Mock(query="账号风险审核团队"),
        ]
        rankings = [corpus, [], corpus, [], [risk]]
        self.search.side_effect = rankings
        self.rerank.side_effect = rankings
        with (
            TemporaryDirectory() as tmp,
            patch("sys.argv", ["query_rewrite", str(self.path), "--output-dir", tmp]),
            patch("evaluation.rag.core.corpus.load_corpus", return_value=corpus),
            patch("builtins.print"),
        ):
            main()
            mixed = RetrievalRun.model_validate_json(Path(tmp, "history-only.json").read_bytes())
            report = Path(tmp, "comparison.md").read_text(encoding="utf-8")

        self.assertEqual(self.invoke.call_count, 3)
        self.assertEqual(self.search.call_count, 5)
        self.assertEqual([row.retrieval_query for row in mixed.results], [None, None, "账号风险审核团队"])
        self.assertEqual(evaluate_run(dataset, mixed, corpus).stages["final"].averages["EvidenceCoverage"], 1)
        self.assertIn("| 全部 | 3 | 2 | 66.7% | 66.7% | 1 | 1 |", report)

    def test_rewrite_dataset(self):
        """专项集应覆盖连续追问、修正、干扰及明确问题和换话题对照。"""
        dataset = select_rewrite_cases(load_dataset(DATASETS_DIR / "dev-query-rewrite.json"))
        self.assertGreaterEqual(len(dataset.cases), 50)
        self.assertTrue(any(not case.input.history for case in dataset.cases))
        self.assertTrue(any(len(case.input.history) >= 2 for case in dataset.cases))
        self.assertTrue({"correction", "distractor", "keep_original", "topic_switch"}
                        <= {case.case_type for case in dataset.cases})
