"""用本地题集和模拟模型验证文本 RAG 端到端评测，不访问外部服务。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.e2e import runner
from evaluation.rag.e2e.__main__ import execute


class EndToEndTest(TestCase):
    """检查路由、改写、检索结果与真实评阅接口的衔接，以及中断后能否安全续跑。"""

    def setUp(self):
        """准备一个含替代证据的退款题，隔离数据库、检索器和模型调用。"""
        self.folder = Path(self.enterContext(TemporaryDirectory())) / "batch"
        self.enterContext(patch("builtins.print"))
        self.dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        self.dataset.cases = self.dataset.cases[:1]
        self.chunks = [
            KnowledgeContextItem(chunk_id=i, file_name=e.document, section_title=e.section, content=e.quote)
            for i, e in enumerate(self.dataset.evidence.values(), 1)
        ]
        self.corpus = self.enterContext(patch("evaluation.rag.core.corpus.load_corpus", return_value=self.chunks))
        self.route = self.enterContext(patch("app.agent.nodes.route_with_details"))
        self.route.return_value.origin = "llm"
        self.route.return_value.update = {"source_route": "rag", "retrieval_reason": "政策", "should_retrieve": True}
        self.rewrite = self.enterContext(patch("app.agent.nodes.rewrite_retrieval_query_node"))
        self.rewrite.return_value = {"retrieval_query": "退款承诺"}
        self.search = self.enterContext(patch("app.rag.retrieval.retrieve_knowledge_details"))
        self.search.return_value = Mock(raw_results=self.chunks, filtered_results=self.chunks,
                                        final_results=[self.chunks[1]], rerank_fallback=False)
        model = self.enterContext(patch.object(runner, "get_llm_model")).return_value
        self.generate = model.invoke
        self.generate.return_value = AIMessage(content="不能保证。")
        self.facts = Mock(return_value={"checks": [
            {"index": 1, "answerQuote": "不能保证", "verdict": "correct", "reason": "已回答。"},
        ]})
        self.relevant = Mock(return_value={"relevant": True})
        self.refusal = Mock(return_value={"abstained": False, "reason": "没有说明资料不足。"})
        model.with_structured_output.side_effect = {
            runner.judge.FactJudgment: Mock(invoke=self.facts),
            runner.relevancy.RelevancyJudgment: Mock(invoke=self.relevant),
            runner.Abstention: Mock(invoke=self.refusal),
        }.__getitem__
        self.extract = Mock(return_value={"claims": []})
        self.enterContext(patch.object(runner.faithfulness, "build_reviewers", return_value=(self.extract, Mock())))

    def report(self):
        """读取当前临时批次的逐题记录和汇总指标。"""
        return json.loads((self.folder / "report.json").read_bytes())

    def test_preview_and_resume(self):
        """预览不产生请求；要点裁判超时后只补评，全部完成后再运行不访问任何外部服务。"""
        execute(self.dataset, self.folder, 2, True)
        self.assertFalse(self.folder.exists())
        self.corpus.assert_not_called()
        self.route.assert_not_called()
        self.facts.side_effect = [TimeoutError(), self.facts.return_value]
        self.assertEqual(execute(self.dataset, self.folder, 2, False), 1)
        self.assertEqual(self.report()["summary"]["answerCases"], 0)
        self.assertEqual(execute(self.dataset, self.folder, 2, False), 0)
        self.assertEqual(execute(self.dataset, self.folder, 2, False), 0)
        self.assertEqual(self.corpus.call_count, 2)
        self.search.assert_called_once_with("退款承诺", runner.config.rag_top_k)
        self.generate.assert_called_once()
        prompt = self.generate.call_args.args[0][-1]["content"]
        self.assertIn(self.dataset.cases[0].input.question, prompt)
        self.assertIn(self.chunks[1].content, prompt)
        self.assertNotIn(self.chunks[0].content, prompt)
        self.assertEqual(self.report()["summary"]["finalCoverage"], 1)
        self.assertEqual(self.report()["summary"]["validCounts"]["faithfulness"], 0)

    def test_wrong_route_and_abstention(self):
        """误判为不检索时不强行检索，拒答结果与正常问答指标分别统计。"""
        self.dataset.cases.append(load_dataset(DATASETS_DIR / "dev-workpilot.json").cases[-1])
        self.route.return_value.update.update(source_route="direct", should_retrieve=False)
        self.assertEqual(execute(self.dataset, self.folder, 2, False), 0)
        self.search.assert_not_called()
        self.rewrite.assert_not_called()
        self.facts.assert_called_once()
        self.refusal.assert_called_once()
        data = self.report()
        self.assertEqual(data["summary"]["answerCases"], 1)
        self.assertEqual(data["summary"]["abstainCases"], 1)
        self.assertEqual(data["summary"]["abstained"], 0)
        self.assertEqual(data["summary"]["finalCoverage"], 0)
        self.assertIn("应查库但未查库", data["results"][0]["issues"])
        self.assertIn("未正确说明资料不足", data["results"][1]["issues"])

    def test_partial_failure_and_changed_corpus(self):
        """忠实度失败时保留成功的其他判断，拒绝跨语料和跨题集补评。"""
        self.extract.side_effect = [TimeoutError(), self.extract.return_value]
        self.assertEqual(execute(self.dataset, self.folder, 1, False), 1)
        self.chunks.reverse()
        with self.assertRaisesRegex(ValueError, "语料"):
            execute(self.dataset, self.folder, 1, False)
        self.chunks.reverse()
        self.assertEqual(execute(self.dataset, self.folder, 1, False), 0)
        self.relevant.assert_called_once()
        self.facts.assert_called_once()
        self.dataset.cases[0].input.question = "修改问题"
        with self.assertRaisesRegex(ValueError, "题集"):
            execute(self.dataset, self.folder, 1, False)

    def test_rerank_loses_evidence(self):
        """初召回包含标注原文而最终缺失时，报告提示检查过滤或重排。"""
        self.search.return_value.final_results = [self.chunks[3]]
        execute(self.dataset, self.folder, 1, False)
        result = self.report()["results"][0]
        self.assertEqual(result["rawCoverage"], 1)
        self.assertEqual(result["finalCoverage"], 0)
        self.assertIn("过滤或重排后缺少标注依据", result["issues"])
