"""从逐条评阅结果计算生成质量指标，不调用模型，也不使用草稿中已有的分数。"""

import argparse
import json
from pathlib import Path
from statistics import fmean
from typing import Literal

from pydantic import BaseModel, Field, StrictBool

from evaluation.rag.core.dataset import Text
from evaluation.rag.generation import SAMPLE_DIR

Scores = dict[str, float | None]
Verdict = Literal["correct", "incorrect", "missing"]
METRIC_NAMES = {
    "correctness": "要点正确率",
    "completeness": "完整性",
    "correctFactCoverage": "正确覆盖率",
    "faithfulness": "忠实度",
    "answerRelevancy": "切题率",
}


class FactCheck(BaseModel):
    """记录一道题的一个必答要点是答对、已答但未达标，还是漏答。"""

    verdict: Verdict


class ClaimCheck(BaseModel):
    """记录回答中的一条事实陈述能否从当次消息中得到支持。"""

    supported: StrictBool


class AnswerReview(BaseModel):
    """只读取定位回答和计算分数所需的字段，忽略评阅理由与旧分数。"""

    case_id: Text = Field(alias="caseId")
    group: Literal["reference", "retrieved"]
    fact_checks: list[FactCheck] = Field(alias="factChecks", min_length=1)
    claim_checks: list[ClaimCheck] = Field(alias="claimChecks")
    relevant: StrictBool


def faithfulness(supported: list[bool]) -> float | None:
    """根据逐条核验结果计算有依据的陈述占比，没有可核实的陈述时返回 None。"""
    return sum(supported) / len(supported) if supported else None


def score_answer(review: AnswerReview) -> Scores:
    """用一份回答的三类判断计算五项指标，分母为零的指标返回 None。"""
    # 从题目出发：每个必答要点判断一次。答错也算回应过，但不算答对。
    verdicts = [check.verdict for check in review.fact_checks]
    required = len(verdicts)
    answered = required - verdicts.count("missing")
    correct = verdicts.count("correct")

    # 从回答出发：额外补充的说法也要检查依据，陈述数不一定等于必答要点数。
    return {
        "correctness": correct / answered if answered else None,
        "completeness": answered / required,
        "correctFactCoverage": correct / required,
        "faithfulness": faithfulness([check.supported for check in review.claim_checks]),
        "answerRelevancy": float(review.relevant),
    }


def macro_average(rows: list[Scores]) -> Scores:
    """对同组各题的分数逐项取平均；某项没有可用分数时，该项返回 None。"""
    averages = {}
    for metric in METRIC_NAMES:
        # 只排除不适用的指标，得分为 0 的题仍然参与平均。
        values = [row[metric] for row in rows if row[metric] is not None]
        averages[metric] = fmean(values) if values else None
    return averages


def score_review(review: dict) -> dict:
    """读取评阅文件中的 results，返回各份回答的分数和两组共同题目的平均分。"""
    results = []
    groups = {"reference": {}, "retrieved": {}}
    for record in review["results"]:
        # 部分核验的诊断分不参与正式配对统计，同时兼容没有 status 的旧评阅文件。
        if record.get("error") or record.get("status") in ("PARTIAL", "FAILED"):
            continue
        row = AnswerReview.model_validate(record)
        group = groups[row.group]
        if row.case_id in group:
            raise ValueError(f"同一道题在同一组重复评分：{row.case_id} / {row.group}")
        scores = score_answer(row)
        group[row.case_id] = scores
        results.append({"caseId": row.case_id, "group": row.group, "scores": scores})

    # 保留未配对回答的单题分数，但两组平均分必须基于同一批题目。
    paired = groups["reference"].keys() & groups["retrieved"].keys()
    summary = {}
    for name, group in groups.items():
        rows = [group[case_id] for case_id in paired]
        summary[name] = {"cases": len(rows), "macroAverage": macro_average(rows)}
    return {"results": results, "summary": summary}


def format_scores(scores: Scores) -> str:
    """将单题或整组分数格式化成一行百分比，不适用的指标显示为短横线。"""
    return "  ".join(
        f"{label} {scores[key]:.1%}" if scores[key] is not None else f"{label} -"
        for key, label in METRIC_NAMES.items()
    )


def print_scores(report: dict) -> None:
    """从评分结果打印每份回答的分数或失败原因，再展示两组配对题的平均分。"""
    for row in report["results"]:
        # 统一报告还包含未完成的评阅，不给它们填零分。
        label = row.get("error") or format_scores(row["scores"])
        print(f"{row['caseId']} / {row['group']}：{label}")
    for name, group in report["summary"].items():
        print(f"{name} 平均（配对 {group['cases']} 题）：{format_scores(group['macroAverage'])}")


def main() -> None:
    """从命令行指定的评阅文件离线重算并打印分数，不改写原文件。"""
    parser = argparse.ArgumentParser(description="根据已评阅的要点、陈述和切题判断计算生成指标")
    parser.add_argument("path", type=Path, nargs="?", default=SAMPLE_DIR / "three-cases-report.json")
    args = parser.parse_args()
    try:
        review = json.loads(args.path.read_text(encoding="utf-8"))
        report = score_review(review)
    except (OSError, ValueError, KeyError) as exc:
        parser.error(f"无法读取或计算评阅结果：{exc}")

    print_scores(report)


if __name__ == "__main__":
    main()
