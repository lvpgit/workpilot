"""用内存中的退款片段验证两组生成输入，不连接数据库或模型。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import Gold, HistoryTurn, load_dataset
from evaluation.rag.generation.inputs import build_generation_inputs, main
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun, chunk_ids


class GenerationInputTest(TestCase):
    """检查证据选择、题目对齐以及生成输入与评分标准的隔离。"""

    def setUp(self):
        """构造包含备选证据和重叠片段的语料，故意让检索记录与题集顺序相反。"""
        self.dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        self.first, self.second = self.dataset.cases
        self.corpus = []
        for cid, key in [(9, "delay-rule"), (7, "channel-rule"), (8, "channel-rule"),
                         (3, "refund-duration"), (4, "refund-check")]:
            evidence = self.dataset.evidence[key]
            self.corpus.append(KnowledgeContextItem(
                chunk_id=cid, file_name=evidence.document, section_title=evidence.section, content=evidence.quote,
            ))
        self.run = RetrievalRun(
            split=self.dataset.split, corpus_version=self.dataset.corpus_version,
            collection="test", top_k=3, hybrid_enabled=True, rerank_provider="model", rerank_top_n=2,
            results=[
                RetrievalRecord(
                    case_id=case.id, case_type=case.case_type, query=case.input.question,
                    retrieval_query="改写后的检索词", raw_ranking=[7, 3, 4], filtered_ranking=[7, 3, 4],
                    final_ranking=ranking, rerank_fallback=False, latency_ms=1,
                )
                for case, ranking in [(self.second, [4, 3]), (self.first, [])]
            ],
        )

    def test_inputs_keep_original_question_and_only_change_context(self):
        """两组使用原问题和同一段历史，片段分别按标注和实际排名排列。"""
        self.second.input.history = [HistoryTurn(user_message="已经退款了", assistant_answer="好的")]
        batch = build_generation_inputs(self.dataset, self.run, self.corpus, [self.second.id])
        self.assertEqual(list(batch.pairs), [self.second.id])
        pair = batch.pairs[self.second.id]
        self.assertEqual(chunk_ids(pair.reference.contexts), [3, 4])
        self.assertEqual(chunk_ids(pair.retrieved.contexts), [4, 3])
        for group in (pair.reference, pair.retrieved):
            self.assertEqual(group.model_dump(exclude={"contexts"}), self.second.input.model_dump())
        self.assertNotIn(self.second.gold.reference_answer, batch.model_dump_json())

    def test_empty_ranking_and_alternative_evidence(self):
        """保留真正的空结果；标准组按 anyOf 顺序选首条证据的首个片段。"""
        batch = build_generation_inputs(self.dataset, self.run, self.corpus)
        self.assertFalse(batch.pending)
        pair = batch.pairs[self.first.id]
        self.assertEqual(chunk_ids(pair.reference.contexts), [7])
        self.assertEqual(pair.retrieved.contexts, [])

    def test_shared_reference_chunk_is_used_once(self):
        """多个要点引用同一个片段时，标准组只发送一次。"""
        self.second.gold.required_facts[1].any_of = ["refund-duration"]
        batch = build_generation_inputs(self.dataset, self.run, self.corpus)
        self.assertEqual(chunk_ids(batch.pairs[self.second.id].reference.contexts), [3])

    def test_incomplete_data_never_becomes_empty_context(self):
        """缺记录、失效片段和无法匹配的原文都要复核，不能当成正常空结果。"""
        self.run.results.pop()
        self.run.results[0].final_ranking = [4, 999]
        batch = build_generation_inputs(self.dataset, self.run, self.corpus)
        self.assertFalse(batch.pairs)
        self.assertIn("缺少检索记录", batch.pending[self.first.id])
        self.assertIn("999", batch.pending[self.second.id])
        batch = build_generation_inputs(self.dataset, self.run, self.corpus[:-1])
        self.assertIn("refund-check", batch.pending[self.second.id])

    def test_only_answer_cases_from_matching_run_are_compared(self):
        """排除无答案题，拒绝选错题号和使用不同语料版本的检索文件。"""
        self.first.gold = Gold(should_retrieve=True, expected_action="abstain")
        batch = build_generation_inputs(self.dataset, self.run, self.corpus)
        self.assertEqual(list(batch.pairs), [self.second.id])
        self.assertFalse(batch.pending)
        with self.assertRaisesRegex(ValueError, "题号"):
            build_generation_inputs(self.dataset, self.run, self.corpus, [self.first.id])
        self.run.corpus_version = "other"
        with self.assertRaisesRegex(ValueError, "corpusVersion"):
            build_generation_inputs(self.dataset, self.run, self.corpus)

    def test_cli_preserves_existing_input(self):
        """指定已存在的批次输入时，在访问语料前停止，保留原始输入文件。"""
        with TemporaryDirectory() as directory, patch("sys.stderr"):
            output = Path(directory) / "baseline.json"
            output.write_text("原批次", encoding="utf-8")
            with patch("sys.argv", ["inputs", "--output", str(output)]), self.assertRaises(SystemExit) as status:
                main()
            self.assertEqual(status.exception.code, 2)
            self.assertEqual(output.read_text(encoding="utf-8"), "原批次")
