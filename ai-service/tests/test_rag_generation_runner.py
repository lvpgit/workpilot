"""用模拟聊天模型检查两组回答的采集、错误记录和文件保存，全程不访问网络。"""

from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

from langchain_core.messages import AIMessage
from pydantic import ValidationError

from app.agent.llm_client import SYSTEM_PROMPT, build_user_prompt
from app.config import config
from app.schemas import KnowledgeContextItem
from evaluation.rag.core.dataset import HistoryTurn
from evaluation.rag.generation.inputs import GenerationBatch, GenerationInput, InputPair
from evaluation.rag.generation.runner import GenerationRun, build_messages, collect_answer, collect_answers, main


class GenerationRunnerTest(TestCase):
    """验证生成评测只使用指定的消息，评分时能复查每次请求的实际内容。"""

    def setUp(self):
        """准备相同的追问，一组有规范，另一组没有检索结果。"""
        history = [HistoryTurn(user_message="我在办理退款", assistant_answer="请问遇到了什么问题？")]
        chunk = KnowledgeContextItem(chunk_id=172, document_title="退款规定", content="一般为一到七个工作日。")
        self.reference = GenerationInput(question="需要多久？", history=history, contexts=[chunk])
        self.retrieved = GenerationInput(question="需要多久？", history=history, contexts=[])
        self.batch = GenerationBatch(
            split="dev", corpus_version="v1", retrieval_file="ranking.json",
            pairs={"refund": InputPair(reference=self.reference, retrieved=self.retrieved)},
            pending={"other": "缺少检索记录"},
        )

    def test_independent_messages_and_text_blocks(self):
        """验证两组独立调用、历史顺序、文本块读取及信息不足时的正常回答。"""
        invoke = Mock(side_effect=[
            AIMessage(content=[{"type": "text", "text": "一到七个工作日。"}]),
            AIMessage(content="现有资料没有说明。"),
        ])
        with patch("builtins.print"):
            first, second = collect_answers(self.batch, invoke)
        self.assertEqual(invoke.call_count, 2)
        self.assertEqual((first.group, first.chunk_ids, first.answer), ("reference", [172], "一到七个工作日。"))
        self.assertEqual((second.group, second.chunk_ids, second.answer), ("retrieved", [], "现有资料没有说明。"))
        for call, record, item in zip(invoke.call_args_list, (first, second), (self.reference, self.retrieved)):
            self.assertIsNone(record.error)
            self.assertEqual(call.args[0], record.messages)
            self.assertEqual(record.messages, [
                {"role": "system", "content": SYSTEM_PROMPT},
                {"role": "user", "content": "我在办理退款"},
                {"role": "assistant", "content": "请问遇到了什么问题？"},
                {"role": "user", "content": build_user_prompt(item.question, item.contexts)},
            ])

    def test_window_keeps_current_question(self):
        """限制消息条数后，保留系统提示词和带片段的当前问题。"""
        with patch.object(config, "AGENT_CONTEXT_MAX_MESSAGES", 2):
            messages = build_messages(self.reference)
        self.assertEqual([msg["role"] for msg in messages], ["system", "user"])
        self.assertIn("一般为一到七个工作日", messages[-1]["content"])

    def test_mismatched_history_is_rejected(self):
        """手动编辑输入导致两组对话历史不一致时，不允许继续对照实验。"""
        self.retrieved.history = []
        with self.assertRaisesRegex(ValidationError, "对话历史必须一致"):
            InputPair(reference=self.reference, retrieved=self.retrieved)

    def test_empty_and_tool_responses_are_not_answers(self):
        """空内容和工具请求都记为失败，不执行工具或生成替代答案。"""
        for response in [
            AIMessage(content="  "),
            AIMessage(content="查询中", tool_calls=[{"name": "test", "args": {}, "id": "1"}]),
        ]:
            with self.subTest(response=response):
                record = collect_answer("refund", "reference", self.reference, Mock(return_value=response))
                self.assertIsNone(record.answer)
                self.assertTrue(record.error)

    @patch("evaluation.rag.generation.runner.get_llm_model")
    def test_cli_saves_partial_results_and_refuses_overwrite(self, get_model):
        """第一组超时不阻塞第二组，保留失败记录但不写异常原文，也不重复调用覆盖文件。"""
        model = get_model.return_value
        model.invoke.side_effect = [TimeoutError("敏感请求内容"), AIMessage(content="信息不足")]
        with TemporaryDirectory() as directory, patch("builtins.print"):
            source = Path(directory) / "cases.json"
            source.write_text(self.batch.model_dump_json(by_alias=True), encoding="utf-8")
            with patch("sys.argv", ["runner", str(source)]):
                with self.assertRaises(SystemExit) as status:
                    main()
                self.assertEqual(status.exception.code, 1)
                output = source.with_name("cases-answers.json")
                text = output.read_text(encoding="utf-8")
                run = GenerationRun.model_validate_json(text)
                self.assertNotIn("敏感请求内容", text)
                self.assertEqual(run.retrieval_file, "ranking.json")
                self.assertIn("TimeoutError", run.results[0].error)
                self.assertEqual(run.results[1].answer, "信息不足")
                with self.assertRaises(SystemExit), patch("sys.stderr"):
                    main()
                self.assertEqual(model.invoke.call_count, 2)
                self.assertEqual(output.read_text(encoding="utf-8"), text)
