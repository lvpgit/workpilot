"""对照同一道题的实际排名和最终回答，汇总文本 RAG 端到端结果。"""

from statistics import fmean

from evaluation.rag.core.dataset import RagCase
from evaluation.rag.generation.metrics import METRIC_NAMES, AnswerReview, macro_average, score_answer
from evaluation.rag.retrieval.metrics import evidence_coverage_at_k


def evaluate(case: RagCase, row: dict, groups: list[set[str]]) -> dict:
    """对照题目要求、执行记录和标注片段，返回单题得分与需要人工复核的环节。"""
    issues = []
    result = {
        "caseId": case.id, "question": case.input.question, "expectedAction": case.gold.expected_action,
        "answer": row.get("record", {}).get("answer"), "trace": row.get("trace"),
        "error": row.get("error"), "issues": issues,
    }
    if not row["completed"]:
        issues.append(row["error"])
        return result

    trace = row["trace"]
    if not trace["searched"]:
        issues.append("应查库但未查库")
    if case.gold.expected_action == "abstain":
        result["abstention"] = row["abstention"]
        if not row["abstention"]["abstained"]:
            issues.append("未正确说明资料不足")
        return result

    # 未查库或空召回同样计入覆盖率，防止漏检题被静默排除。
    for name, ranking in (("rawCoverage", trace["rawRanking"]), ("finalCoverage", trace["finalRanking"])):
        result[name] = evidence_coverage_at_k(groups, ranking, max(1, len(ranking)))
    if trace["searched"] and result["finalCoverage"] < 1:
        issues.append("初召回缺少标注依据" if result["rawCoverage"] < 1 else "过滤或重排后缺少标注依据")

    scores = score_answer(AnswerReview.model_validate({**row, "caseId": case.id, "group": "retrieved"}))
    result["scores"] = scores
    if scores["correctFactCoverage"] < 1:
        issues.append("要点有误或遗漏")
    if scores["faithfulness"] is not None and scores["faithfulness"] < 1:
        issues.append("存在待核实陈述")
    if not row["relevant"]:
        issues.append("未切题")
    return result


def summarize(results: list[dict]) -> dict:
    """分开统计可回答题、无答案题和失败项，给每个生成指标保留有效样本数。"""
    completed = [r for r in results if not r["error"]]
    answers = [r for r in completed if "scores" in r]
    refusals = [r for r in completed if "abstention" in r]
    scores = [r["scores"] for r in answers]
    return {
        "total": len(results), "completed": len(completed),
        "searched": sum(r["trace"]["searched"] for r in completed),
        "answerCases": len(answers), "allFactsCorrect": sum(s["correctFactCoverage"] == 1 for s in scores),
        "abstainCases": len(refusals), "abstained": sum(r["abstention"]["abstained"] for r in refusals),
        "rawCoverage": fmean(r["rawCoverage"] for r in answers) if answers else None,
        "finalCoverage": fmean(r["finalCoverage"] for r in answers) if answers else None,
        "macroAverage": macro_average(scores),
        "validCounts": {name: sum(s[name] is not None for s in scores) for name in METRIC_NAMES},
    }


def percent(value: float | None) -> str:
    """将比例显示为百分比，未定义时显示短横线。"""
    return "-" if value is None else f"{value:.2%}"


def render_report(summary: dict, results: list[dict]) -> str:
    """将汇总和问题清单写成 Markdown 文本，链接到包含原始消息与判分依据的单题记录。"""
    lines = [
        "# 文本 RAG 端到端评测", "",
        f"评测完成 {summary['completed']}/{summary['total']}，其中实际查库 {summary['searched']} 题。"
        "失败项不参与质量指标。", "",
        f"- 可回答题：全部要点答对 {summary['allFactsCorrect']}/{summary['answerCases']}。",
        f"- 无答案题：明确说明资料不足 {summary['abstained']}/{summary['abstainCases']}。",
        f"- 可回答题的平均证据覆盖率：初召回 {percent(summary['rawCoverage'])}，"
        f"最终 {percent(summary['finalCoverage'])}。", "",
        "| 可回答题指标 | 平均分 | 有效题数 |", "| --- | ---: | ---: |",
    ]
    for key, label in METRIC_NAMES.items():
        lines.append(f"| {label} | {percent(summary['macroAverage'][key])} | {summary['validCounts'][key]} |")
    lines.extend(["", "## 待复核", "", "下面的标签是排查线索，不是对错误原因的最终判定。", ""])
    for number, result in enumerate(results, 1):
        if result["issues"]:
            lines.append(f"- [{result['caseId']}](cases/{number:03}.json)：{'；'.join(result['issues'])}")
    if not any(r["issues"] for r in results):
        lines.append("无。")
    return "\n".join(lines) + "\n"
