"""用本地退款样例和内存片段验证各阶段得分和报告，不依赖 MySQL、向量库或模型。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.retrieval.evaluator import evaluate_run
from evaluation.rag.retrieval.reporter import build_report, write_report
from evaluation.rag.retrieval.runner import RetrievalRecord, RetrievalRun


class EvaluatorTest(TestCase):
    """验证从证据定位、按题号对齐到逐题评分、汇总和生成报告的全过程。"""

    def setUp(self):
        """构造两道退款题，片段 172 同时包含两题需要的证据，第二题需要额外的 175。"""
        self.dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        evidence = self.dataset.evidence
        self.corpus = [
            KnowledgeContextItem(
                chunk_id=172, file_name=evidence["channel-rule"].document,
                section_title=evidence["channel-rule"].section,
                content=evidence["channel-rule"].quote + evidence["refund-duration"].quote,
            ),
            KnowledgeContextItem(
                chunk_id=175, file_name=evidence["refund-check"].document,
                section_title=evidence["refund-check"].section, content=evidence["refund-check"].quote,
            ),
            KnowledgeContextItem(
                chunk_id=179, file_name=evidence["delay-rule"].document,
                section_title=evidence["delay-rule"].section, content=evidence["delay-rule"].quote,
            ),
        ]
        self.run = RetrievalRun(
            split=self.dataset.split, corpus_version=self.dataset.corpus_version,
            collection="test", top_k=3, hybrid_enabled=True, rerank_provider="model", rerank_top_n=2,
            results=[
                RetrievalRecord(
                    case_id=case.id, case_type=case.case_type, query=case.input.question,
                    raw_ranking=raw, filtered_ranking=raw, final_ranking=final,
                    rerank_fallback=False, latency_ms=10,
                )
                for case, raw, final in [
                    (self.dataset.cases[0], [172, 175, 179], [172, 175]),
                    (self.dataset.cases[1], [175, 179, 172], [175, 172]),
                ]
            ],
        )

    def test_compare_same_k_by_case_id(self):
        """采集顺序颠倒时仍按题号对齐，同一 K 下重排补齐第二题的依据。"""
        self.run.results.reverse()
        result = evaluate_run(self.dataset, self.run, self.corpus, k=2)
        raw, final = result.stages["raw"], result.stages["final"]
        self.assertEqual(raw.by_case["refund-promise"]["EvidenceCoverage"], 1)
        self.assertEqual(raw.by_case["refund-duration-and-check"]["EvidenceCoverage"], 0.5)
        self.assertEqual(raw.averages["EvidenceCoverage"], 0.75)
        self.assertEqual(final.averages["EvidenceCoverage"], 1)
        self.assertEqual(final.averages["HitRate"], 1)
        self.assertEqual(final.averages["MRR"], 1)
        self.assertEqual(final.averages["Precision"], 0.75)
        self.assertEqual(final.averages["Recall"], 0.75)
        self.assertGreater(final.averages["nDCG"], raw.averages["nDCG"])

    def test_stage_limits_and_fallback(self):
        """默认按采集上限截断，过滤和回退使用各自的真实排名，不删除语料外的片段。"""
        self.run.hybrid_enabled = False
        row = self.run.results[1]
        row.filtered_ranking = [999, 175]
        row.raw_ranking = [999, 175, 172]
        row.final_ranking = row.filtered_ranking
        row.rerank_fallback = True
        result = evaluate_run(self.dataset, self.run, self.corpus)
        self.assertEqual([stage.k for stage in result.stages.values()], [3, 3, 2])
        self.assertEqual(result.unknown_chunk_ids, [999])
        self.assertEqual(result.fallback_cases, [row.case_id])
        self.assertEqual(result.stages["raw"].by_case[row.case_id]["Recall"], 1)
        self.assertEqual(result.stages["filtered"].by_case[row.case_id]["Recall"], 0.5)
        self.assertEqual(result.stages["final"].by_case[row.case_id]["RR"], 0.5)

    def test_missing_and_empty_rankings_are_scored(self):
        """缺少采集记录与合法空结果均计零分，但只标记真正缺少记录的题号。"""
        self.run.results.pop()
        self.run.results[0].final_ranking = []
        result = evaluate_run(self.dataset, self.run, self.corpus)
        self.assertEqual(result.missing_rankings, ["refund-duration-and-check"])
        self.assertEqual(result.stages["raw"].averages["HitRate"], 0.5)
        self.assertEqual(result.stages["final"].averages["HitRate"], 0)

    def test_pending_and_non_answer_are_excluded(self):
        """待复核和无需查库的题不进入分母；完全没有可评题时不输出伪零分。"""
        self.dataset.cases.append(load_dataset(DATASETS_DIR / "dev.json").cases[-1])
        self.corpus.pop()
        result = evaluate_run(self.dataset, self.run, self.corpus)
        self.assertEqual(result.pending, {"refund-promise": ["delay-rule"]})
        self.assertEqual(list(result.stages["final"].by_case), ["refund-duration-and-check"])
        with self.assertRaisesRegex(ValueError, "没有可评分"):
            evaluate_run(self.dataset, self.run, [])

    def test_mismatched_inputs_and_invalid_cutoff(self):
        """拒绝混用题集、重复题号、变更后的问题及超出采集上限的统一 K。"""
        row = self.run.results[0]
        for changes in [
            {"split": "test"}, {"corpus_version": "other"}, {"results": [row, row]},
            {"results": [row.model_copy(update={"query": "新问题"})]},
        ]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                evaluate_run(self.dataset, self.run.model_copy(update=changes), self.corpus)
        for k in (0, 3):
            with self.subTest(k=k), self.assertRaises(ValueError):
                evaluate_run(self.dataset, self.run, self.corpus, k)

    def test_write_reports(self):
        """复用评分结果生成两种报告，核对分题型汇总、逐题缺失要点和截断位置。"""
        self.run.results[1].raw_ranking = [175, 175, 999, 172]
        self.run.results[1].filtered_ranking = [175, 179, 888]
        result = evaluate_run(self.dataset, self.run, self.corpus, k=2)
        with TemporaryDirectory() as tmp:
            markdown, data = write_report(self.dataset, self.run, result, Path("test.json"), Path(tmp))
            report = json.loads(data.read_text(encoding="utf-8"))
            text = markdown.read_text(encoding="utf-8")

        self.assertEqual(report["stages"]["raw"]["averages"], result.stages["raw"].averages)
        self.assertEqual(report["stages"]["raw"]["byType"]["multi_section"]["averages"]["Recall"], 0.5)
        self.assertEqual(report["unknownChunkIds"], [888, 999])
        details = report["cases"][1]["stages"]
        self.assertEqual(details["raw"]["ranking"], [175, 999])
        self.assertEqual(details["filtered"]["unknownChunkIds"], [])
        self.assertEqual(details["raw"]["missingFacts"], ["一般为 1 到 7 个工作日"])
        self.assertEqual(details["final"]["missingFacts"], [])
        self.assertIn("原始召回@2", text)
        self.assertIn("一般为 1 到 7 个工作日", text)
        self.assertIn("评分范围内有语料外片段", text)

    def test_report_preserves_denominator(self):
        """同题型缺排名的题仍计零分，待复核和非回答题分别列出且不参与汇总。"""
        self.dataset.cases[1].case_type = self.dataset.cases[0].case_type
        self.dataset.cases.append(load_dataset(DATASETS_DIR / "dev.json").cases[-1])
        self.run.results.pop()
        result = evaluate_run(self.dataset, self.run, self.corpus)
        report = build_report(self.dataset, self.run, result)
        group = report["stages"]["final"]["byType"]["fact_lookup"]
        self.assertEqual(group["count"], 2)
        self.assertEqual(group["averages"]["HitRate"], 0.5)
        self.assertEqual(report["cases"][1]["reviewReasons"], ["缺少采集记录"])
        self.assertEqual(report["excluded"], {"greeting": "skip"})

        result = evaluate_run(self.dataset, self.run, self.corpus[:-1])
        report = build_report(self.dataset, self.run, result)
        self.assertEqual(report["pending"], {"refund-promise": ["delay-rule"]})
        self.assertEqual(report["scored"], 1)

    def test_report_compares_only_equal_cutoffs(self):
        """证据不足要列出，但不能把不同 K 或重排回退导致的差异当成排序退化。"""
        row = self.run.results[1]
        row.raw_ranking = [175, 172, 179]
        row.final_ranking = [175, 179]
        result = evaluate_run(self.dataset, self.run, self.corpus)
        report = build_report(self.dataset, self.run, result)
        self.assertEqual(report["cases"][1]["reviewReasons"], ["最终证据不全"])

        result = evaluate_run(self.dataset, self.run, self.corpus, k=2)
        report = build_report(self.dataset, self.run, result)
        self.assertIn("证据覆盖率下降", report["cases"][1]["reviewReasons"])
        self.assertIn("nDCG 下降", report["cases"][1]["reviewReasons"])

        row.final_ranking = []
        row.rerank_fallback = True
        result = evaluate_run(self.dataset, self.run, self.corpus, k=2)
        report = build_report(self.dataset, self.run, result)
        self.assertEqual(report["cases"][1]["reviewReasons"], ["重排回退", "最终未命中"])
