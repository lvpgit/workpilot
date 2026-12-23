"""读取并检查 RAG 评测集。在 ai-service 目录运行 python -m evaluation.rag.core.dataset。"""

import argparse
from pathlib import Path
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StrictBool, StringConstraints, model_validator
from pydantic.alias_generators import to_camel

from evaluation import DATASETS_DIR

DEFAULT_DATASET = DATASETS_DIR / "dev.json"
Text = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]


class DatasetModel(BaseModel):
    """统一使用 JSON 驼峰字段，并拒绝拼错或未定义的标注字段。"""

    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")


class HistoryTurn(DatasetModel):
    """保存追问前的一轮对话，不包含本轮的参考答案。"""

    user_message: Text
    assistant_answer: Text


class QueryInput(DatasetModel):
    """限定被测系统可见的输入，防止参考答案混入检索或生成。"""

    question: Text
    history: list[HistoryTurn] = Field(default_factory=list)


class Evidence(DatasetModel):
    """用文档、章节和原文定位证据，避免依赖重新切分后会变化的 Chunk ID。"""

    document: Text
    section: Text
    quote: Text


class ReferenceFact(DatasetModel):
    """保留检索标注；生成评测可单独限定作答要求，或把该项标为补充信息。"""

    fact: Text
    any_of: list[Text] = Field(min_length=1)
    answer_criterion: Text | None = None
    supplementary: StrictBool = False


class Gold(DatasetModel):
    """保存评分标准，分别标注是否应查库、查完应如何回应。"""

    should_retrieve: StrictBool
    expected_action: Literal["answer", "abstain", "clarify", "skip"]
    reference_answer: Text | None = None
    required_facts: list[ReferenceFact] = Field(default_factory=list)

    @model_validator(mode="after")
    def check_action(self) -> "Gold":
        """根据本条标注的预期行为检查答案和证据要求，返回一致的评分标准。"""
        # skip 只测是否正确绕过知识库；abstain 则需要先查库，再说明资料不足。
        if self.expected_action == "skip" and self.should_retrieve:
            raise ValueError("跳过知识库的题目不能要求检索")
        if self.expected_action in ("answer", "abstain") and not self.should_retrieve:
            raise ValueError("知识库作答和资料不足题需要先检索")
        if self.expected_action == "answer":
            if not self.reference_answer or not self.required_facts:
                raise ValueError("可回答的问题必须提供参考答案和必答要点")
            if all(point.supplementary for point in self.required_facts):
                raise ValueError("可回答的问题至少要保留一个非补充要点")
            if any(p.supplementary and p.answer_criterion for p in self.required_facts):
                raise ValueError("补充要点不能同时设置必答要求")
        elif self.required_facts:
            raise ValueError("只有 answer 类型参与必答事实覆盖率评测")
        return self


class RagCase(DatasetModel):
    """将一道题的输入与评分标准配对，使用稳定 ID 对比不同实验的结果。"""

    id: Text
    case_type: Text
    input: QueryInput
    gold: Gold


class RagDataset(DatasetModel):
    """组织同一语料版本下的评测题和可跨题复用的证据。"""

    split: Literal["dev", "test"]
    corpus_version: Text
    evidence: dict[Text, Evidence]
    cases: list[RagCase] = Field(min_length=1)

    @model_validator(mode="after")
    def check_references(self) -> "RagDataset":
        """检查整批题目的 ID 和证据引用，返回可按题目 ID 对齐的评测集。"""
        seen = set()
        for case in self.cases:
            if case.id in seen:
                raise ValueError(f"题目 ID 重复：{case.id}")
            seen.add(case.id)
            for point in case.gold.required_facts:
                for evidence_id in point.any_of:
                    if evidence_id not in self.evidence:
                        raise ValueError(f"题目 {case.id} 引用了不存在的证据：{evidence_id}")
        return self


def load_dataset(path: Path) -> RagDataset:
    """从指定 JSON 文件读取评测集，返回通过字段校验和跨题检查的样本与证据。"""
    return RagDataset.model_validate_json(path.read_text(encoding="utf-8"))


def main() -> None:
    """校验命令行指定的评测文件，未指定时展示开发样例的题目与预期行为。"""
    parser = argparse.ArgumentParser(description="校验 RAG 评测集，不调用模型或知识库")
    parser.add_argument("path", nargs="?", type=Path, default=DEFAULT_DATASET)
    dataset = load_dataset(parser.parse_args().path)
    print(f"{dataset.split} / {dataset.corpus_version}：{len(dataset.cases)} 道题，{len(dataset.evidence)} 条证据")
    for case in dataset.cases:
        print(f"[{case.id}] {case.input.question} -> {case.gold.expected_action}")


if __name__ == "__main__":
    main()
