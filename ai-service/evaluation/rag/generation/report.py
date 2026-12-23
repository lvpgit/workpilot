"""按原始回答合并三份裁判报告，离线计算五项生成指标和评阅成功率。"""

import argparse
import json
from pathlib import Path
from statistics import fmean

from evaluation.rag.generation import SAMPLE_ANSWERS, faithfulness_path
from evaluation.rag.generation.faithfulness_prompts import DEFAULT_VERSION
from evaluation.rag.generation.metrics import METRIC_NAMES, print_scores, score_review

JUDGES = {"facts": "必答要点", "faithfulness": "忠实度", "relevancy": "回答相关性"}
Key = tuple[str, str]


def index_rows(report: dict, name: str) -> dict[Key, dict]:
    """用题号和组别为一份报告建立索引，重复记录直接报错，避免后来的判断覆盖前一份。"""
    rows = {}
    for row in report["results"]:
        key = row["caseId"], row["group"]
        if not key[0] or key[1] not in ("reference", "retrieved"):
            raise ValueError(f"{name}的题号或组别无效：{key}")
        if key in rows:
            raise ValueError(f"{name}存在重复记录：{key}")
        rows[key] = row
    return rows


def index_review(review: dict, name: str, batch: dict, answers: dict[Key, dict]) -> dict[Key, dict]:
    """核对裁判报告与采集批次、回答原文，返回按题号和组别索引的判断，供续跑和汇总共用。"""
    for field, expected in batch.items():
        if review[field] != expected:
            raise ValueError(f"{name} 的 {field} 与采集文件不一致")
    rows = index_rows(review, name)
    # 同一批次重新采集后，题号不变但回答可能已经改变。
    for key, row in rows.items():
        if key not in answers:
            raise ValueError(f"{name} 存在采集文件中没有的回答：{key}")
        if row["answer"] != answers[key]["answer"]:
            raise ValueError(f"{name} 的回答原文不一致：{key}")
    return rows


def merge_answer(answer: dict, reviews: dict[str, dict]) -> dict:
    """合并一份回答的三类判断，缺失或失败时保留已有判断和原因，不把失败当作答错。"""
    errors = []
    if answer.get("error") or not (answer["answer"] or "").strip():
        errors.append("回答采集失败或内容为空")
    for name, label in JUDGES.items():
        row = reviews[name]
        if not row:
            errors.append(f"{label}：缺少评阅记录")
        elif row.get("error"):
            errors.append(f"{label}：{row['error']}")

    # 无可核实陈述不等于评阅失败，此时只有忠实度不适用。
    facts, faith, relevance = reviews["facts"], reviews["faithfulness"], reviews["relevancy"]
    status = faith.get("status")
    if faith and not faith.get("error"):
        if status not in ("COMPLETED", "NO_CLAIMS"):
            errors.append(f"忠实度：未完成核验（{status}）")
        elif bool(faith["claimChecks"]) != (status == "COMPLETED"):
            raise ValueError(f"忠实度状态与陈述数量不符：{answer['caseId']} / {answer['group']}")
    if facts and relevance and facts["question"] != relevance["question"]:
        raise ValueError(f"两个裁判收到的问题不一致：{answer['caseId']} / {answer['group']}")

    return {
        "caseId": answer["caseId"], "group": answer["group"],
        "question": facts.get("question") or relevance.get("question"),
        "history": relevance.get("history"), "answer": answer["answer"],
        "factChecks": facts.get("factChecks"), "claimChecks": faith.get("claimChecks"),
        **({"supplementaryFacts": facts["supplementaryFacts"]} if facts.get("supplementaryFacts") else {}),
        "relevant": relevance.get("relevant"), "relevanceReason": relevance.get("relevanceReason"),
        "status": "FAILED" if errors and status != "PARTIAL" else status,
        "error": "；".join(errors) or None,
    }


def build_report(answers_path: Path, *, facts: Path, faithfulness: Path, relevancy: Path) -> dict:
    """读取采集文件和三份裁判报告，返回含逐题判断、分数、配对平均和评阅成功率的统一报告。"""
    # 1. 以采集记录为准。即使某个裁判漏掉一份回答，它仍在成功率的分母中。
    run = json.loads(answers_path.read_text(encoding="utf-8"))
    answers = index_rows(run, "采集文件")
    if not answers:
        raise ValueError("采集文件中没有回答记录")
    batch = {"sourceFile": answers_path.name, "split": run["split"], "corpusVersion": run["corpusVersion"]}

    # 2. 先核对批次，再逐份比对回答原文，防止同名文件重新采集后混入旧判断。
    judges = {}
    indexed = {}
    dataset = None
    for name, path in (("facts", facts), ("faithfulness", faithfulness), ("relevancy", relevancy)):
        report = json.loads(path.read_text(encoding="utf-8"))
        indexed[name] = index_review(report, path.name, batch, answers)
        # 忠实度裁判直接读取采集消息，只有另外两类裁判使用题集。
        if name != "faithfulness":
            if dataset is not None and report["dataset"] != dataset:
                raise ValueError("要点裁判与相关性裁判使用的题集不一致")
            dataset = report["dataset"]
        judges[name] = {
            "file": path.name, "provider": report["judgeProvider"],
            "model": report["judgeModel"], "promptVersion": report["judgePromptVersion"],
        }

    # 3. 复用同一套评分规则，只按判断重算，忽略裁判报告中的旧分数。
    results = []
    for key, answer in answers.items():
        reviews = {name: rows.get(key, {}) for name, rows in indexed.items()}
        results.append(merge_answer(answer, reviews))
    scored = score_review({"results": results})
    scores = {(row["caseId"], row["group"]): row["scores"] for row in scored["results"]}
    for row in results:
        row["scores"] = scores.get((row["caseId"], row["group"]))
    return {
        **batch, "dataset": dataset, "model": run["model"], "promptVersion": run["promptVersion"],
        "judges": judges,
        "reviewStats": {"total": len(results), "completed": len(scores), "successRate": len(scores) / len(results)},
        "summary": scored["summary"], "results": results,
    }


def compare_reports(previous: dict, current: dict) -> list[str]:
    """对照同一批回答的新旧报告，返回相同评分要求和相同有效样本上的分数变化。"""
    old = index_rows(previous, "旧报告")
    new = index_rows(current, "新报告")
    if old.keys() != new.keys() or any(old[k]["answer"] != new[k]["answer"] for k in old):
        raise ValueError("新旧报告的回答不一致，不能比较")

    # 一个组失败就不能配对。评分要求有变化的题仍计入各自总分，但不参与直接比较。
    valid = {key for key in old if old[key].get("scores") and new[key].get("scores")}
    paired = {case for case, group in valid if group == "reference" and (case, "retrieved") in valid}
    changed = set()
    for key in valid:
        before, after = old[key]["factChecks"], new[key]["factChecks"]
        if [p.get("answerCriterion", p["fact"]) for p in before] != [p.get("answerCriterion", p["fact"]) for p in after]:
            changed.add(key[0])
    shared = paired - changed
    lines = [f"两版均配对 {len(paired)} 题，排除评分要求变化的 {len(paired & changed)} 题，同口径比较 {len(shared)} 题。"]
    for group, label in (("reference", "标准组"), ("retrieved", "实际检索组")):
        for metric, name in METRIC_NAMES.items():
            # 没有陈述或没有已回答要点时，该指标可能只在一版有值。
            pairs = [(old[c, group]["scores"][metric], new[c, group]["scores"][metric]) for c in shared]
            values = [(a, b) for a, b in pairs if a is not None and b is not None]
            if values:
                before_mean, after_mean = map(fmean, zip(*values))
                lines.append(f"{label} {name}（{len(values)} 题）：{before_mean:.2%} -> {after_mean:.2%}")
    return lines


def main(argv: list[str] | None = None, *, reuse: bool = False, previous: Path | None = None) -> None:
    """按命令行或传入参数离线汇总评阅；一键运行时允许复用与重算结果一致的报告。"""
    parser = argparse.ArgumentParser(description="合并三份生成评阅结果并计算指标，不调用模型")
    parser.add_argument("path", nargs="?", type=Path, default=SAMPLE_ANSWERS, help="原始回答采集文件")
    parser.add_argument("--facts", type=Path, help="必答要点报告")
    parser.add_argument("--faithfulness", type=Path, help="忠实度报告")
    parser.add_argument("--relevancy", type=Path, help="回答相关性报告")
    parser.add_argument("--output", type=Path, help="统一报告路径，不覆盖已有文件")
    args = parser.parse_args(argv)
    prefix = args.path.stem.removesuffix("-answers")
    output = args.output or args.path.with_name(f"{prefix}-report.json")
    if output.exists() and not reuse:
        parser.error(f"文件已存在，请用 --output 指定新文件：{output}")
    try:
        report = build_report(
            args.path,
            facts=args.facts or args.path.with_name(f"{prefix}-facts-v2.json"),
            faithfulness=args.faithfulness or faithfulness_path(args.path, DEFAULT_VERSION),
            relevancy=args.relevancy or args.path.with_name(f"{prefix}-relevancy.json"),
        )
        # 如果某份评阅被单独更新过，旧报告不能代表这次重新计算的结果。
        if reuse and output.exists():
            if json.loads(output.read_bytes()) != report:
                parser.error("已有报告与本次汇总不一致，请用 generation.report --output 另存报告")
        else:
            output.parent.mkdir(parents=True, exist_ok=True)
            with output.open("x", encoding="utf-8") as file:
                json.dump(report, file, ensure_ascii=False, indent=2)
    except (OSError, KeyError, TypeError, ValueError) as exc:
        parser.error(f"无法合并生成评阅：{exc}")

    print_scores(report)
    if previous:
        for line in compare_reports(json.loads(previous.read_bytes()), report):
            print(line)
    stats = report["reviewStats"]
    print(f"评阅成功 {stats['completed']}/{stats['total']}（{stats['successRate']:.1%}），结果：{output}")
    if stats["completed"] < stats["total"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
