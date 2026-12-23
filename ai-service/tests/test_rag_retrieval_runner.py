"""验证检索采集的题目范围、排名顺序及 JSON 保存，不请求模型或向量库。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, call, patch

from app.rag.retrieval import RagRetrievalResult
from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.retrieval.runner import RetrievalRun, collect_rankings, main


class RetrievalRunnerTest(TestCase):
    """检查一次检索如何转换为可供后续评分的逐题数据。"""

    def test_collect_only_retrieval_questions(self):
        """需要查库的题各执行一次，保留空排名和资料不足题，不向检索器传入历史或答案。"""
        dataset = load_dataset(DATASETS_DIR / "dev.json")
        retriever = Mock(return_value=RagRetrievalResult([], [], []))
        records = collect_rankings(dataset, retriever)

        self.assertEqual([row.case_id for row in records], [
            "password-duration", "password-vs-risk", "risk-follow-up", "unknown-review-deadline",
        ])
        self.assertEqual(retriever.call_args_list, [call(row.query) for row in records])
        self.assertEqual(records[2].query, "具体哪个团队负责？")
        self.assertEqual(records[3].final_ranking, [])

    def test_cli_preserves_rankings(self):
        """用模拟检索结果运行命令行入口，核对三份排名、回退状态及离线反序列化。"""
        a = KnowledgeContextItem(chunk_id=172, content="片段原文")
        b = KnowledgeContextItem(chunk_id=175, content="另一片段")
        results = [
            RagRetrievalResult([b, a, b], [b], [a, b]),
            RagRetrievalResult([a, b], [a], [a], rerank_fallback=True),
        ]
        with TemporaryDirectory() as tmp:
            output = Path(tmp) / "run" / "rankings.json"
            argv = ["runner", str(DATASETS_DIR / "dev-refund.json"), "--output", str(output)]
            with (
                patch("sys.argv", argv),
                patch("app.rag.retrieval.retrieve_knowledge_details", side_effect=results),
                patch("builtins.print"),
            ):
                main()
            saved = output.read_text(encoding="utf-8")

        self.assertIn('"rawRanking"', saved)
        self.assertNotIn("片段原文", saved)
        run = RetrievalRun.model_validate_json(saved)
        first, second = run.results
        self.assertEqual(first.raw_ranking, [175, 172, 175])
        self.assertEqual(first.filtered_ranking, [175])
        self.assertEqual(first.final_ranking, [172, 175])
        self.assertGreaterEqual(first.latency_ms, 0)
        self.assertFalse(first.rerank_fallback)
        self.assertTrue(second.rerank_fallback)

    def test_invalid_rankings_and_errors_stop_collection(self):
        """缺失片段 ID 或检索异常时报告题号，不能把失败算成空排名。"""
        dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        invalid = RagRetrievalResult([KnowledgeContextItem(content="缺少编号")], [], [])
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*chunkId"):
            collect_rankings(dataset, Mock(return_value=invalid))
        with self.assertRaisesRegex(RuntimeError, "refund-promise.*超时"):
            collect_rankings(dataset, Mock(side_effect=TimeoutError("检索超时")))
