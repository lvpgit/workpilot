"""用预先标好对错的示例回答检查要点裁判，单独报告判断分歧和评阅失败。"""

import argparse
import json
from collections.abc import Callable
from pathlib import Path

from pydantic import TypeAdapter

from app.agent.llm_client import get_llm_model
from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import DatasetModel, RagCase, RagDataset, Text, load_dataset
from evaluation.rag.generation import CALIBRATION_DIR
from evaluation.rag.generation.judge import PROMPT_VERSION, FactJudgment, scoring_facts, try_judge_facts
from evaluation.rag.generation.metrics import Verdict
from evaluation.rag.generation.runner import Messages


class Sample(DatasetModel):
    """同一道题可配多种示例回答，expected 按原题必答要点的顺序标注。"""

    id: Text
    case_id: Text
    answer: Text
    expected: list[Verdict]


def validate_samples(dataset: RagDataset, samples: list[Sample], version: str) -> dict[str, RagCase]:
    """按选定版本检查所有预标样本，返回按题号索引的可回答题，防止发起无效调用。"""
    cases = {c.id: c for c in dataset.cases if c.gold.expected_action == "answer"}
    # 先检查所有标注，防止漏标时 zip 截短或把错误的题目交给裁判。
    if not samples or len({s.id for s in samples}) != len(samples):
        raise ValueError("校准样本为空或样本编号重复")
    for sample in samples:
        case = cases.get(sample.case_id)
        if case is None or len(sample.expected) != len(scoring_facts(case, version)):
            raise ValueError(f"样本 {sample.id} 的题号或预期标签数量与题集不符")
    return cases


def calibrate(
    dataset: RagDataset, samples: list[Sample], invoke: Callable[[Messages], FactJudgment],
    *, version: str = "v2",
) -> dict:
    """用指定版本评阅示例回答，返回逐项判断、有效要点数和与预标标签的一致数。"""
    cases = validate_samples(dataset, samples, version)
    results = []
    matched = evaluated = 0
    for sample in samples:
        # 预期标签只用于事后比较，不能泄露给裁判。调用失败也不能算作漏答。
        checks, error = try_judge_facts(cases[sample.case_id], sample.answer, invoke, version=version)
        actual = [check["verdict"] for check in checks]
        if error is None:
            evaluated += len(actual)
            matched += sum(a == b for a, b in zip(actual, sample.expected, strict=True))
        results.append({**sample.model_dump(by_alias=True), "factChecks": checks, "error": error})
        print(f"{sample.id}：预期 {sample.expected}，实际 {error or actual}", flush=True)
    total = sum(len(sample.expected) for sample in samples)
    return {"total": total, "evaluated": evaluated, "matched": matched, "results": results}


def main() -> None:
    """读取独立校准样本，调用当前裁判并另存结果，不修改真实回答的评阅文件。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=CALIBRATION_DIR / "judge-calibration-v2.json")
    args = parser.parse_args()
    if args.output.exists():
        parser.error(f"文件已存在，请用 --output 指定新文件：{args.output}")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
    samples = TypeAdapter(list[Sample]).validate_json((DATASETS_DIR / "dev-fact-judge.json").read_bytes())
    judge = get_llm_model().with_structured_output(FactJudgment)
    report = calibrate(dataset, samples, judge.invoke)
    with args.output.open("x", encoding="utf-8") as file:
        json.dump({"judgeModel": config.llm_model, "judgePromptVersion": PROMPT_VERSION, **report},
                  file, ensure_ascii=False, indent=2)
    print(f"有效判断 {report['evaluated']}/{report['total']}，其中一致 {report['matched']} 项：{args.output}")
    if report["evaluated"] != report["total"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
