"""在临时目录用模拟语料和模型验证一键生成评测，不访问数据库或模型服务。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.generation import faithfulness, judge, pipeline, relevancy, runner
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun


class GenerationPipelineTest(TestCase):
    """检查完整流程、续跑、部分失败和批次校验对实际调用次数的影响。"""

    def setUp(self):
        """准备一题两组的检索数据和四个模拟模型入口，保留真实的文件读写、评阅和计分。"""
        root = Path(self.enterContext(TemporaryDirectory()))
        self.enterContext(patch("builtins.print"))
        self.enterContext(patch("sys.stderr"))
        dataset_path = DATASETS_DIR / "dev-refund.json"
        dataset = load_dataset(dataset_path)
        case = dataset.cases[0]
        corpus = [
            KnowledgeContextItem(chunk_id=i, file_name=e.document, section_title=e.section, content=e.quote)
            for i, e in enumerate(dataset.evidence.values(), start=1)
        ]
        self.corpus = self.enterContext(patch("evaluation.rag.core.corpus.load_corpus", return_value=corpus))
        ranking = RetrievalRun(
            split=dataset.split, corpus_version=dataset.corpus_version, collection="test", top_k=1,
            hybrid_enabled=True, rerank_provider=None, rerank_top_n=None,
            results=[RetrievalRecord(
                case_id=case.id, case_type=case.case_type, query=case.input.question,
                raw_ranking=[1], filtered_ranking=[1], final_ranking=[1], rerank_fallback=False, latency_ms=1,
            )],
        )
        run = root / "ranking.json"
        run.write_text(ranking.model_dump_json(by_alias=True), encoding="utf-8")
        self.source = root / "batch.json"
        self.output = root / "batch-report.json"
        self.args = [str(self.source), "--dataset", str(dataset_path), "--run", str(run)]

        self.answer = self.enterContext(patch.object(runner, "get_llm_model")).return_value.invoke
        self.answer.return_value = AIMessage(content="不知道。")
        self.facts = Mock(return_value={"checks": [
            {"index": 1, "verdict": "missing", "answerQuote": "", "reason": "没有回答。"},
        ]})
        self.extract = Mock(return_value={"claims": []})
        self.relevant = Mock(return_value={"relevant": False})
        for module, invoke in ((judge, self.facts), (faithfulness, self.extract), (relevancy, self.relevant)):
            model = self.enterContext(patch.object(module, "get_llm_model")).return_value
            model.with_structured_output.return_value.invoke = invoke

    def test_preview_does_not_create_input_or_call_services(self):
        """没有输入文件时预览也不能查库、调用模型或写出文件。"""
        pipeline.main([*self.args, "--preview"])
        self.corpus.assert_not_called()
        self.answer.assert_not_called()
        self.assertFalse(self.source.exists())
        self.assertFalse(self.output.exists())

    def test_single_command_then_reuse(self):
        """同一命令执行两次，第二次不再查询语料或调用模型，汇总结果不变。"""
        pipeline.main(self.args)
        original = self.output.read_bytes()
        result = json.loads(original)
        self.assertEqual(result["reviewStats"]["completed"], 2)
        self.assertEqual(result["summary"]["retrieved"]["cases"], 1)
        pipeline.main(self.args)
        self.corpus.assert_called_once()
        for invoke in (self.answer, self.facts, self.extract, self.relevant):
            self.assertEqual(invoke.call_count, 2)
        self.assertEqual(self.output.read_bytes(), original)

    def test_rejudge_isolated_then_retry(self):
        """复评复用回答和切题评阅，失败项只在新版目录补评，原始批次保持不变。"""
        args = [*self.args, "--rejudge"]
        with self.assertRaises(SystemExit):
            pipeline.main(args)
        self.answer.assert_not_called()
        pipeline.main(self.args)
        originals = {p: p.read_bytes() for p in self.source.parent.glob("*.json")}
        folder = self.source.parent / "batch-rejudge"
        pipeline.main([*args, "--preview"])
        self.assertFalse(folder.exists())

        self.facts.side_effect = [TimeoutError(), self.facts.return_value]
        self.extract.side_effect = [self.extract.return_value, TimeoutError()]
        with self.assertRaises(SystemExit) as status:
            pipeline.main(args)
        self.assertEqual(status.exception.code, 1)
        for module in (judge, faithfulness):
            module.get_llm_model.assert_called_with(model="deepseek-v4.1-flash-1017")
            self.assertEqual(module.get_llm_model.call_count, 2)
        self.facts.side_effect = None
        self.extract.side_effect = None
        pipeline.main([*args, "--retry-failed"])
        for module in (judge, faithfulness):
            module.get_llm_model.assert_called_with(model="deepseek-v4.1-flash-1017")
            self.assertEqual(module.get_llm_model.call_count, 3)
        report = json.loads((folder / "batch-retries" / "001" / "batch-report.json").read_bytes())
        self.assertEqual(report["reviewStats"]["completed"], 2)
        baseline = json.loads(originals[self.output])
        self.assertEqual(report["model"], baseline["model"])
        self.assertEqual(report["judges"]["relevancy"], baseline["judges"]["relevancy"])
        self.assertEqual(report["judges"]["facts"]["model"], "deepseek-v4.1-flash-1017")
        self.assertEqual(report["judges"]["faithfulness"]["model"], "deepseek-v4.1-flash-1017")
        self.assertEqual(report["judges"]["facts"]["promptVersion"], "required-facts-v3")
        self.assertEqual(report["judges"]["faithfulness"]["promptVersion"], "faithfulness-v4")
        self.assertEqual(self.facts.call_args.args[0][0]["content"], judge.FACT_PROMPTS["v3"])
        self.assertEqual((self.answer.call_count, self.relevant.call_count), (2, 2))
        self.assertEqual((self.facts.call_count, self.extract.call_count), (5, 5))
        self.corpus.assert_called_once()
        for path, original in originals.items():
            self.assertEqual(path.read_bytes(), original)

    def test_rejudge_rejects_foreign_model_before_next_stage(self):
        """提示词相同但模型不同时，续跑应在调用另一个裁判前停止。"""
        pipeline.main(self.args)
        args = [*self.args, "--rejudge"]
        with patch.object(faithfulness, "main", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            pipeline.main(args)
        path = self.source.parent / "batch-rejudge" / "batch-facts-v3.json"
        review = json.loads(path.read_bytes())
        review["judgeModel"] = "unrelated-judge"
        path.write_text(json.dumps(review), encoding="utf-8")
        with self.assertRaises(SystemExit) as status:
            pipeline.main(args)
        self.assertEqual(status.exception.code, 2)
        self.assertEqual(self.extract.call_count, 2)

    def test_rejudge_reuses_latest_report_and_rejects_mixed_versions(self):
        """首先读取已经补评的原批次，若新版缓存被替换则在继续调用模型前报错。"""
        pipeline.main(self.args)
        args = [*self.args, "--rejudge"]
        pipeline.main(args)
        pipeline.main(args)
        self.assertEqual(self.facts.call_count, 4)
        folder = self.source.parent / "batch-rejudge"
        (folder / "batch-facts-v3.json").write_bytes(self.source.with_name("batch-facts-v2.json").read_bytes())
        with self.assertRaises(SystemExit) as status:
            pipeline.main(args)
        self.assertEqual(status.exception.code, 2)
        self.assertEqual(self.facts.call_count, 4)

    def test_interruption_resumes_from_first_unsaved_stage(self):
        """在忠实度评阅中断后重新执行，已有回答和要点报告不再生成。"""
        with patch.object(faithfulness, "main", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            pipeline.main(self.args)
        self.relevant.assert_not_called()
        pipeline.main(self.args)
        self.assertEqual(self.answer.call_count, 2)
        self.assertEqual(self.facts.call_count, 2)
        self.assertTrue(self.output.is_file())

    def test_partial_failure_still_generates_report(self):
        """一份回答超时后继续评阅另一份，保存报告并用退出码 1 提示未评完。"""
        self.answer.side_effect = [TimeoutError(), AIMessage(content="不知道。")]
        with self.assertRaises(SystemExit) as status:
            pipeline.main(self.args)
        self.assertEqual(status.exception.code, 1)
        self.assertEqual(json.loads(self.output.read_bytes())["reviewStats"]["completed"], 1)
        self.assertEqual(self.relevant.call_count, 1)

    def test_inconsistent_review_stops_before_remaining_calls(self):
        """已有要点评阅对应的回答被替换时，续跑须在调用其他裁判之前停止。"""
        with patch.object(faithfulness, "main", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            pipeline.main(self.args)
        path = self.source.with_name("batch-facts-v2.json")
        data = json.loads(path.read_bytes())
        data["results"][0]["answer"] = "另一批的回答"
        path.write_text(json.dumps(data), encoding="utf-8")
        with self.assertRaises(SystemExit) as status:
            pipeline.main(self.args)
        self.assertEqual(status.exception.code, 2)
        self.extract.assert_not_called()
        self.relevant.assert_not_called()

    def test_retry_only_failed_judges_and_keep_first_reports(self):
        """补评按裁判和回答挑选，预览不写文件，第二轮只重试第一轮仍失败的判断。"""
        self.facts.side_effect = [TimeoutError(), self.facts.return_value]
        self.extract.side_effect = [self.extract.return_value, TimeoutError()]
        with self.assertRaises(SystemExit):
            pipeline.main(self.args)
        originals = {path: path.read_bytes() for path in self.source.parent.glob("*.json")}
        args = [*self.args, "--retry-failed"]
        folder = self.source.parent / "batch-retries"
        pipeline.main([*args, "--preview"])
        self.assertFalse(folder.exists())
        self.facts.side_effect = None
        self.extract.side_effect = TimeoutError()
        with self.assertRaises(SystemExit) as status:
            pipeline.main(args)
        self.assertEqual(status.exception.code, 1)
        first = json.loads((folder / "001" / self.output.name).read_bytes())
        self.assertEqual(first["reviewStats"]["completed"], 1)
        self.extract.side_effect = None
        pipeline.main(args)
        pipeline.main(args)
        second = json.loads((folder / "002" / self.output.name).read_bytes())
        self.assertEqual(second["reviewStats"]["completed"], 2)
        self.assertFalse((folder / "003").exists())
        self.assertEqual((self.answer.call_count, self.relevant.call_count), (2, 2))
        self.assertEqual((self.facts.call_count, self.extract.call_count), (3, 4))
        for path, data in originals.items():
            self.assertEqual(path.read_bytes(), data)

    def test_retry_skips_failed_generation_and_does_not_start_new_batch(self):
        """补评不能触发新的采集任务，也不能为没有回答的记录调用裁判。"""
        args = [*self.args, "--retry-failed"]
        with self.assertRaises(SystemExit):
            pipeline.main(args)
        self.corpus.assert_not_called()
        self.answer.side_effect = [TimeoutError(), AIMessage(content="不知道。")]
        self.relevant.side_effect = TimeoutError()
        with self.assertRaises(SystemExit):
            pipeline.main(self.args)
        self.relevant.side_effect = None
        with self.assertRaises(SystemExit) as status:
            pipeline.main(args)
        self.assertEqual(status.exception.code, 1)
        self.assertEqual(self.answer.call_count, 2)
        self.assertEqual(self.relevant.call_count, 2)
        self.assertEqual((self.facts.call_count, self.extract.call_count), (1, 1))

    def test_retry_after_interrupted_merge_only_rebuilds_report(self):
        """补评已写出但汇总被中断时，再次执行只生成缺失的汇总报告。"""
        self.relevant.side_effect = [TimeoutError(), self.relevant.return_value]
        with self.assertRaises(SystemExit):
            pipeline.main(self.args)
        self.relevant.side_effect = None
        args = [*self.args, "--retry-failed"]
        with patch.object(pipeline.report, "main", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            pipeline.main(args)
        pipeline.main(args)
        result = self.source.parent / "batch-retries" / "001" / self.output.name
        self.assertEqual(json.loads(result.read_bytes())["reviewStats"]["completed"], 2)
        self.assertEqual(self.relevant.call_count, 3)
