"""从原始回答和已有评阅中挑选失败项，按裁判补评，另存结果后重新计算五项指标。"""

import json
from pathlib import Path

from app.config import config
from evaluation.rag.core.dataset import RagCase, load_dataset
from evaluation.rag.generation import DEFAULT_JUDGE_MODEL, faithfulness, judge, relevancy, report
from evaluation.rag.generation.faithfulness_prompts import DEFAULT_VERSION
from evaluation.rag.generation.runner import GenerationRecord, GenerationRun

Pair = tuple[RagCase, GenerationRecord]


def review_versions(rejudge: bool) -> dict[str, str]:
    """按原始评测或新版复评选择三类裁判版本，供执行、续跑和补评统一校验。"""
    return {
        "facts": "required-facts-v3" if rejudge else judge.PROMPT_VERSION,
        "faithfulness": "faithfulness-v4" if rejudge else f"faithfulness-{DEFAULT_VERSION}",
        "relevancy": relevancy.PROMPT_VERSION,
    }


def check_judge_model(review: dict, path: Path, *, rejudge: bool) -> None:
    """校验报告中的裁判与当前任务匹配，防止续跑或补评时混入其他模型的判断。"""
    expected = DEFAULT_JUDGE_MODEL if rejudge else config.llm_model
    if (review["judgeProvider"], review["judgeModel"]) != (config.llm_provider, expected):
        raise ValueError(f"{path.name} 的裁判与当前任务不一致，应为 {config.llm_provider} / {expected}")


def review_failed(
    name: str, pairs: list[Pair], previous: dict[report.Key, dict], version: str, model_name: str,
) -> list[dict]:
    """只为指定裁判创建模型，返回失败回答的新判断，保留忠实度已核验的陈述。"""
    if name == "facts":
        model = judge.get_llm_model(model=model_name).with_structured_output(judge.FactJudgment)
        return judge.review_answers(pairs, model.invoke, version=version)
    if name == "relevancy":
        model = relevancy.get_llm_model(model=model_name).with_structured_output(relevancy.RelevancyJudgment)
        return [relevancy.review_answer(case.input, row, model.invoke) for case, row in pairs]

    extract, verify = faithfulness.build_reviewers(version, model_name=model_name)
    results = []
    for case, row in pairs:
        checks = previous.get((case.id, row.group), {}).get("claimChecks")
        results.append(faithfulness.review_answer(row, extract, verify, version=version, previous=checks))
    return results


def retry_failed(
    answers: Path, dataset: Path, paths: dict[str, Path], output: Path, *, preview: bool,
    previous_report: Path | None = None,
) -> None:
    """核对原始批次，按最近一次评阅选出未完成项；预览只列清单，执行时分轮保存并汇总。"""
    run = GenerationRun.model_validate_json(answers.read_bytes())
    pairs = judge.match_answers(load_dataset(dataset), run)
    records = report.index_rows(run.model_dump(by_alias=True), answers.name)
    source = {"sourceFile": answers.name, "split": run.split, "corpusVersion": run.corpus_version}

    # 每轮只保存有变动的裁判文件。中途退出后，已保存的裁判结果也能在下一轮复用。
    versions = review_versions(previous_report is not None)
    folder = output.parent / (answers.stem.removesuffix("-answers") + "-retries")
    rounds = sorted((p for p in folder.glob("*") if p.is_dir() and p.name.isdigit()), key=lambda p: int(p.name))
    latest = dict(paths)
    jobs = {}
    for name, original in paths.items():
        # 复评只改变要点和忠实度，切题评阅始终引用基准批次的文件。
        if previous_report and name == "relevancy":
            continue
        path = next((p / original.name for p in reversed(rounds) if (p / original.name).is_file()), original)
        latest[name] = path
        review = json.loads(path.read_bytes())
        rows = report.index_review(review, path.name, source, records)
        if review.get("dataset", dataset.name) != dataset.name or review["judgePromptVersion"] != versions[name]:
            raise ValueError(f"{path.name} 与当前题集或裁判版本不一致，不能混合补评")

        # 采集失败时没有答案可评。答错、漏答、跑题或资料不足都是有效判断，不重评。
        pending = []
        for case, row in pairs:
            if row.error or not row.answer or not row.answer.strip():
                continue
            old = rows.get((case.id, row.group))
            if not old or old.get("error") or old.get("status") in ("PARTIAL", "FAILED"):
                pending.append((case, row))
        print(f"{report.JUDGES[name]}：待补评 {len(pending)} 份")
        if pending or previous_report:
            check_judge_model(review, path, rejudge=previous_report is not None)
        if pending:
            jobs[name] = (review, rows, pending)
            for case, row in pending:
                print(f"  {case.id} / {row.group}")

    if jobs:
        number = int(rounds[-1].name) + 1 if rounds else 1
        dest = folder / f"{number:03d}"
        print(f"补评结果目录：{dest}", flush=True)
    else:
        # 上次可能在裁判已写盘、汇总尚未生成时中断，此时只需离线补齐报告。
        dest = rounds[-1] if rounds else output.parent
        print(f"没有可补评的裁判记录。汇总报告：{dest / output.name}")
    if preview:
        return

    # 先校验所有来源，再开始付费调用。仅按题号和组别替换本裁判的失败记录。
    if jobs:
        dest.mkdir(parents=True, exist_ok=False)
    for name, (review, rows, pending) in jobs.items():
        print(f"正在补评{report.JUDGES[name]}，共 {len(pending)} 份", flush=True)
        updates = review_failed(name, pending, rows, versions[name].rsplit("-", 1)[-1], review["judgeModel"])
        for row in updates:
            rows[row["caseId"], row["group"]] = row
        review["results"] = list(rows.values())
        latest[name] = dest / paths[name].name
        with latest[name].open("x", encoding="utf-8") as file:
            json.dump(review, file, ensure_ascii=False, indent=2)

    # 汇总仍使用同一批原始回答和原评分公式。若有失败，报告写完后仍返回退出码 1。
    args = [str(answers), "--output", str(dest / output.name)]
    for name, path in latest.items():
        args.extend([f"--{name}", str(path)])
    report.main(args, reuse=not jobs, previous=previous_report)
