"""对照检索证据与两组回答，找出实际回答中需要复核的要点和陈述。全程离线。"""

import argparse
import json
from pathlib import Path

from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.generation import GENERATION_DIR, latest_file
from evaluation.rag.generation.report import index_review, index_rows

ISSUES = {
    "missingEvidence": "答错或漏答，未召回对应证据",
    "availableEvidence": "答错或漏答，已召回对应证据",
    "unsupported": "有陈述缺乏依据或与资料矛盾",
    "offTopic": "回答不切题",
    "judgeReview": "同一句原文的两项判断值得复核",
}
VERDICTS = {"correct": "答对", "incorrect": "答错", "missing": "漏答"}


def review_quotes(facts: list[dict], claims: list[dict]) -> list[dict]:
    """对照同一回答中的要点和陈述，返回需复核的引文及两位裁判的理由，不据此改判。"""
    # 两个裁判的标准不同。有依据的陈述也可能只答对一部分，不能直接认定裁判出错。
    checks = []
    for fact in facts:
        for claim in claims:
            if not fact["answerQuote"] or fact["answerQuote"] != claim["answerQuote"]:
                continue
            if (fact["verdict"], claim["verdict"]) in {("incorrect", "supported"), ("correct", "contradicted")}:
                checks.append({
                    "quote": fact["answerQuote"], "factReason": fact["reason"], "claimReason": claim["reason"],
                })
    return checks


def analyze_pair(final: dict, reference: dict, retrieved: dict) -> dict:
    """对照最终排名和两份成功评阅，返回实际回答的问题、对应证据及标准组表现。"""
    case_id = retrieved["caseId"]
    facts = retrieved["factChecks"]
    standard = reference["factChecks"]
    missing = set(final["missingFacts"]) - set(retrieved.get("supplementaryFacts", []))
    names = [item["fact"] for item in facts]
    if not names or names != [item["fact"] for item in standard] or not missing.issubset(names):
        raise ValueError(f"两组回答或检索报告的必答要点不一致：{case_id}")

    # 逐个要点检查是否有对应证据。另一项缺资料，并不能解释当前要点为什么答错。
    problems = []
    for fact, other in zip(facts, standard, strict=True):
        if fact["verdict"] != "correct":
            problems.append({
                **fact, "referenceVerdict": other["verdict"],
                "issue": "missingEvidence" if fact["fact"] in missing else "availableEvidence",
            })

    # 即使所有必答要点都答对了，额外补充的内容也可能没有依据。
    claims = retrieved["claimChecks"]
    unsupported = [c for c in claims if c["supported"] is False]
    quotes = review_quotes(facts, claims)
    issues = {p["issue"] for p in problems}
    if unsupported:
        issues.add("unsupported")
    if retrieved["relevant"] is False:
        issues.add("offTopic")
    if quotes:
        issues.add("judgeReview")
    return {
        "caseId": case_id, "question": retrieved["question"], "history": retrieved["history"],
        "issues": [key for key in ISSUES if key in issues],
        "ranking": final["ranking"], "missingFacts": [fact for fact in names if fact in missing],
        "referenceAnswer": reference["answer"], "answer": retrieved["answer"],
        "referenceCoverage": reference["scores"]["correctFactCoverage"],
        "retrievedCoverage": retrieved["scores"]["correctFactCoverage"],
        "factProblems": problems, "unsupportedClaims": unsupported,
        "offTopicReason": retrieved["relevanceReason"] if not retrieved["relevant"] else None,
        "reviewQuotes": quotes,
    }


def analyze(answers: Path, report: Path, retrieval: Path) -> dict:
    """核对采集文件、生成报告和检索报告，返回配对题的分类统计、问题明细和未配对原因。"""
    run = json.loads(answers.read_bytes())
    generation = json.loads(report.read_bytes())
    search = json.loads(retrieval.read_bytes())
    # 1. 复用汇总阶段的回答原文校验，允许生成批次只采集了检索题集中的部分问题。
    batch = {key: run[key] for key in ("split", "corpusVersion")}
    if any(search["run"][k] != value for k, value in batch.items()):
        raise ValueError("检索报告与回答的数据划分或语料版本不一致")
    records = index_rows(run, answers.name)
    reviews = index_review(generation, report.name, {**batch, "sourceFile": answers.name}, records)
    cases = {c["caseId"]: c for c in search["cases"]}
    if not records or len(cases) != len(search["cases"]):
        raise ValueError("采集文件为空或检索报告中有重复题号")

    # 2. 与生成评分保持同一分母。漏评和评阅失败单列，不当成模型答错。
    pending = {}
    findings = []
    ids = dict.fromkeys(key[0] for key in records)
    for case_id in ids:
        errors = {}
        for group in ("reference", "retrieved"):
            row = reviews.get((case_id, group))
            if not row or row.get("error") or row.get("scores") is None:
                errors[group] = (row or {}).get("error") or "缺少有效评阅"
        if errors:
            pending[case_id] = errors
            continue

        # 3. 报告可能只统计 Top K，必须核对模型实际收到的全部片段及其顺序。
        case = cases.get(case_id)
        if not case or case["missingRanking"]:
            raise ValueError(f"缺少对应的检索排名：{case_id}")
        final = case["stages"]["final"]
        if final["unknownChunkIds"] or final["ranking"] != records[case_id, "retrieved"]["chunkIds"]:
            raise ValueError(f"检索片段无效或与回答采集时不一致，请核对排名和 K：{case_id}")
        reference, retrieved = reviews[case_id, "reference"], reviews[case_id, "retrieved"]
        if case["question"] != retrieved["question"] or reference["question"] != retrieved["question"]:
            raise ValueError(f"检索与生成的问题不一致：{case_id}")
        result = analyze_pair(final, reference, retrieved)
        if result["issues"]:
            findings.append(result)

    # 4. 优先展示标准组答得更好的题。同一题每类只计一次，不累加为总题数。
    findings.sort(key=lambda row: row["retrievedCoverage"] - row["referenceCoverage"])
    source = report.resolve()
    if source.is_relative_to(answers.resolve().parent):
        source = source.relative_to(answers.resolve().parent)
    return {
        "sources": {"answers": answers.name, "generation": source.as_posix(), "retrieval": retrieval.name},
        "total": len(ids), "paired": len(ids) - len(pending), "pending": pending,
        "lowerCoverage": sum(c["retrievedCoverage"] < c["referenceCoverage"] for c in findings),
        "factErrors": sum(bool(c["factProblems"]) for c in findings),
        "counts": {key: sum(key in c["issues"] for c in findings) for key in ISSUES},
        "cases": findings,
    }


def render_markdown(data: dict) -> str:
    """把分析结果整理成按题复核的清单，列出回答原文、问题要点和裁判理由。"""
    lines = [
        "# 生成评测：错误案例分析", "",
        f"共 {data['total']} 题，成功配对 {data['paired']} 题，实际检索组有 {len(data['cases'])} 题需复核。"
        f"其中 {data['factErrors']} 题存在答错或漏答，{len(data['cases']) - data['factErrors']} 题的必答要点全部答对。"
        f"与标准组比较，{data['lowerCoverage']} 题的正确覆盖率下降。", "",
        "按题统计，同一题可有多个标签。标签只提示排查方向，不代表已确定原因。", "",
        "| 复核原因 | 题数 |", "| --- | ---: |",
    ]
    for key, label in ISSUES.items():
        lines.append(f"| {label} | {data['counts'][key]} |")
    if data["pending"]:
        lines.extend(["", "## 未参与对比", ""])
        for case_id, errors in data["pending"].items():
            for group, reason in errors.items():
                lines.append(f"- {case_id} / {group}：{reason}")

    # 复核时先看两组原文，再看对应的要点和陈述，避免只依据分数推断原因。
    for case in data["cases"]:
        lines.extend([
            "", f"## {case['question']}（{case['caseId']}）", "",
            f"正确覆盖率：标准组 {case['referenceCoverage']:.1%}，实际检索组 {case['retrievedCoverage']:.1%}。"
            f"检索片段：{case['ranking']}", "",
        ])
        for turn in case["history"] or []:
            lines.extend([f"**之前的问题**：{turn['userMessage']}", "", f"**之前的回答**：{turn['assistantAnswer']}", ""])
        lines.extend([f"**标准组回答**：{case['referenceAnswer']}", "", f"**实际组回答**：{case['answer']}", ""])
        for fact in case["factProblems"]:
            criterion = fact.get("answerCriterion", fact["fact"]).rstrip("。")
            lines.append(f"- **{ISSUES[fact['issue']]}**：{criterion}（标准组{VERDICTS[fact['referenceVerdict']]}，"
                         f"实际组{VERDICTS[fact['verdict']]}）。{fact['reason']}")
        for claim in case["unsupportedClaims"]:
            label = "与资料矛盾" if claim["verdict"] == "contradicted" else "依据不足"
            lines.append(f"- **{label}**：{claim['claim'].rstrip('。')}。{claim['reason']}")
        if case["offTopicReason"]:
            lines.append(f"- **不切题**：{case['offTopicReason']}")
        for check in case["reviewQuotes"]:
            lines.append(f"- **复核原文**：{check['quote']}  \n"
                         f"  要点裁判：{check['factReason']}  \n  忠实度裁判：{check['claimReason']}")
    return "\n".join(lines) + "\n"


def latest_report(answers: Path) -> Path:
    """根据回答文件找到已有汇总的最新补评轮次，没有补评报告时返回首轮报告路径。"""
    prefix = answers.stem.removesuffix("-answers")
    return latest_file(answers, f"{prefix}-report.json")


def main(argv: list[str] | None = None) -> None:
    """按命令行参数分析本地报告，在所选轮次旁单独保存可读清单和结构化明细。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("answers", type=Path, nargs="?", help="回答采集文件",
                        default=GENERATION_DIR / "dev-workpilot" / "baseline-answers.json")
    parser.add_argument("--report", type=Path, help="指定生成报告，默认读取最新已汇总轮次")
    parser.add_argument("--retrieval", type=Path, help="检索评分报告，默认使用开发集 K=3 的结果",
                        default=OUTPUTS_DIR / "dev-workpilot-retrieval-k3-report.json")
    parser.add_argument("--output-dir", type=Path, help="另存分析结果的目录")
    args = parser.parse_args(argv)
    report = args.report or latest_report(args.answers)
    folder = args.output_dir or report.parent / (report.stem.removesuffix("-report") + "-bad-cases")
    try:
        data = analyze(args.answers, report, args.retrieval)
        files = {"report.md": render_markdown(data), "report.json": json.dumps(data, ensure_ascii=False, indent=2)}
        # 重复运行可复用相同的结果，不覆盖旧实验或人工批注。
        folder.mkdir(parents=True, exist_ok=True)
        for name, content in files.items():
            path = folder / name
            if path.exists() and path.read_text(encoding="utf-8") != content:
                parser.error(f"文件已有其他内容，请用 --output-dir 另存：{path}")
        for name, content in files.items():
            path = folder / name
            if not path.exists():
                with path.open("x", encoding="utf-8") as file:
                    file.write(content)
    except (OSError, KeyError, TypeError, ValueError) as exc:
        parser.error(f"无法分析错误案例：{exc}")

    print(f"生成报告：{report}")
    print(f"配对 {data['paired']}/{data['total']} 题，需复核 {len(data['cases'])} 题，答错或漏答 {data['factErrors']} 题，"
          f"正确覆盖率下降 {data['lowerCoverage']} 题")
    for key, label in ISSUES.items():
        print(f"{label}：{data['counts'][key]} 题")
    print(f"复核清单：{folder / 'report.md'}")


if __name__ == "__main__":
    main()
