"""用模拟裁判验证切题判断、追问上下文和异常记录，不请求模型服务。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import HistoryTurn, load_dataset
from evaluation.rag.generation.metrics import AnswerReview, score_answer
from evaluation.rag.generation.relevancy import RelevancyJudgment, main, review_answer
from evaluation.rag.generation.runner import GenerationRecord, GenerationRun


class RelevancyTest(TestCase):
    """检查裁判只根据问题和回答判断相关性，并区分跑题与无效评阅。"""

    def setUp(self):
        """为每个用例准备退款题和一份带检索片段的采集记录。"""
        self.dataset = load_dataset(DATASETS_DIR / "dev-refund.json")
        self.case = self.dataset.cases[1]
        self.row = GenerationRecord(
            case_id=self.case.id, group="reference", chunk_ids=[172], latency_ms=10, error=None,
            messages=[{"role": "user", "content": self.case.input.question + "\n仅生成时使用的资料"}],
            answer="可以开电子发票。",
        )

    def test_follow_up_uses_history_but_not_evidence_or_labels(self):
        """验证追问保留上下文，裁判看不到分组、资料或评分标准，跑题可按现有规则得零分。"""
        query = self.case.input
        query.history = [HistoryTurn(user_message="我在等退款。", assistant_answer="请问等了多久？")]
        invoke = Mock(return_value=RelevancyJudgment(relevant=False, relevance_reason="答成了开票问题。"))
        result = review_answer(query, self.row, invoke)
        invoke.assert_called_once()
        system, user = invoke.call_args.args[0]
        self.assertEqual(system["role"], "system")
        self.assertEqual(json.loads(user["content"]), {
            "question": query.question, "history": [{"userMessage": "我在等退款。", "assistantAnswer": "请问等了多久？"}],
            "answer": self.row.answer,
        })
        self.assertIsNone(result["error"])
        self.assertEqual(result["relevanceReason"], "答成了开票问题。")
        review = AnswerReview.model_validate({**result, "factChecks": [{"verdict": "missing"}], "claimChecks": []})
        self.assertEqual(score_answer(review)["answerRelevancy"], 0.0)

    def test_invalid_or_missing_judgment_is_not_off_topic(self):
        """检查非法标签不记零分，而没有附带理由的有效判断仍然保留。"""
        for data in ({}, {"relevant": "false"}, {"relevant": 0}, {"relevant": None}):
            with self.subTest(data=data):
                result = review_answer(self.case.input, self.row, Mock(return_value=data))
                self.assertIsNone(result["relevant"])
                self.assertIn("ValidationError", result["error"])
        valid = review_answer(self.case.input, self.row, Mock(return_value={"relevant": True}))
        self.assertIs(valid["relevant"], True)
        self.assertIsNone(valid["error"])

    def test_unavailable_answer_does_not_call_judge(self):
        """确认采集失败或文本为空时跳过模型调用，并保留失败记录。"""
        invoke = Mock()
        for update in ({"answer": " "}, {"answer": None}, {"error": "采集异常"}):
            result = review_answer(self.case.input, self.row.model_copy(update=update), invoke)
            self.assertIsNone(result["relevant"])
            self.assertIn("跳过", result["error"])
        invoke.assert_not_called()

    @patch("evaluation.rag.generation.relevancy.get_llm_model")
    def test_cli_preview_failure_isolation_and_output_protection(self, get_model):
        """以模拟模型运行两组评阅，验证预览免费、失败脱敏、后续结果可用且重跑不覆盖文件。"""
        run = GenerationRun(
            split=self.dataset.split, corpus_version=self.dataset.corpus_version,
            input_file="cases.json", retrieval_file=None, provider="test", model="demo", prompt_version="v1",
            results=[self.row, self.row.model_copy(update={"group": "retrieved", "answer": "一到七个工作日。"})],
        )
        with TemporaryDirectory() as folder:
            path = Path(folder) / "sample-answers.json"
            path.write_text(run.model_dump_json(by_alias=True), encoding="utf-8")
            output = path.with_name("sample-relevancy.json")
            args = ["relevancy", str(path), "--dataset", str(DATASETS_DIR / "dev-refund.json")]
            with patch("sys.argv", [*args, "--preview"]), patch("builtins.print"):
                main()
            get_model.assert_not_called()
            self.assertFalse(output.exists())

            invoke = get_model.return_value.with_structured_output.return_value.invoke
            invoke.side_effect = [RuntimeError("敏感请求正文"), {"relevant": True, "relevanceReason": "回应了时限。"}]
            with patch("sys.argv", args), patch("builtins.print"), self.assertRaises(SystemExit) as exit_info:
                main()
            self.assertEqual(exit_info.exception.code, 1)
            contents = output.read_text(encoding="utf-8")
            first, second = json.loads(contents)["results"]
            self.assertNotIn("敏感请求正文", contents)
            self.assertIn("RuntimeError", first["error"])
            self.assertIsNone(first["relevant"])
            self.assertIs(second["relevant"], True)
            self.assertEqual(second["group"], "retrieved")
            with patch("sys.argv", args), patch("sys.stderr"), self.assertRaises(SystemExit) as retry:
                main()
            self.assertEqual(retry.exception.code, 2)
            self.assertEqual(invoke.call_count, 2)
            self.assertEqual(output.read_text(encoding="utf-8"), contents)
