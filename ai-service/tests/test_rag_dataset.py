"""验证评测集在调用模型之前就能发现标注错误。"""

from unittest import TestCase

from pydantic import ValidationError

from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import Gold, RagDataset, load_dataset

DEV_FILE = DATASETS_DIR / "dev.json"


class RagDatasetTest(TestCase):
    """检查样例的输入边界、预期行为和题目间的引用关系。"""

    def test_input_excludes_gold(self):
        """确认只传入题目输入时，系统拿不到参考答案和标准证据。"""
        for case in load_dataset(DEV_FILE).cases:
            self.assertEqual(set(case.input.model_dump()), {"question", "history"})

    def test_invalid_labels(self):
        """拒绝缺少答案依据的可答题，以及与检索要求矛盾的行为。"""
        for action, retrieve in [("answer", True), ("abstain", False), ("skip", True)]:
            with self.subTest(action=action), self.assertRaises(ValidationError):
                Gold(should_retrieve=retrieve, expected_action=action)

    def test_duplicate_case_id(self):
        """确认重复题号不会悄悄覆盖另一条题目的评测结果。"""
        data = load_dataset(DEV_FILE).model_dump()
        data["cases"].append(data["cases"][0])
        with self.assertRaisesRegex(ValidationError, "题目 ID 重复"):
            RagDataset.model_validate(data)

    def test_missing_evidence(self):
        """确认标注指向缺失证据时，会报告出错的题目和证据 ID。"""
        data = load_dataset(DEV_FILE).model_dump()
        del data["evidence"]["password-limit"]
        with self.assertRaisesRegex(ValidationError, "password-duration.*password-limit"):
            RagDataset.model_validate(data)
