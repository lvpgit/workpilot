"""一条命令完成生成评测：准备输入、采集回答、运行三类裁判并离线汇总。"""

import argparse
import json
from collections.abc import Callable
from pathlib import Path

from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.generation import DEFAULT_JUDGE_MODEL, GENERATION_DIR, faithfulness_path, latest_file
from evaluation.rag.generation import faithfulness, inputs, judge, relevancy, report, runner
from evaluation.rag.generation.retry import check_judge_model, retry_failed, review_versions

DEFAULT_INPUT = GENERATION_DIR / "dev-workpilot" / "baseline.json"


def check_batch(path: Path, dataset_path: Path, answers: Path, ranking: Path | None, cached: list[Path]) -> None:
    """核对已有输入、题集和可选的回答文件，在调用模型前拦截跨批次混用。"""
    batch = inputs.GenerationBatch.model_validate_json(path.read_bytes())
    dataset = load_dataset(dataset_path)
    if ranking and batch.retrieval_file != ranking.name:
        raise ValueError("指定的检索排名与已有输入来源不一致，请换一个批次路径")
    if (batch.split, batch.corpus_version) != (dataset.split, dataset.corpus_version):
        raise ValueError("生成输入与题集的数据划分或语料版本不一致")
    if not batch.pairs:
        raise ValueError("没有可评测的题目，请检查输入文件中的 pending")
    cases = {case.id: case.input for case in dataset.cases if case.gold.expected_action == "answer"}
    for key, pair in batch.pairs.items():
        query = cases.get(key)
        if not query or (query.question, query.history) != (pair.reference.question, pair.reference.history):
            raise ValueError(f"生成输入与题集的问题或历史不一致：{key}")
    print(f"已配对 {len(batch.pairs)} 题，共 {2 * len(batch.pairs)} 份回答，待复核 {len(batch.pending)} 题")

    # 文件同名不一定是同一批回答。还要确认每题两组都在，且知识片段与原输入对应。
    if answers.exists():
        run = runner.GenerationRun.model_validate_json(answers.read_bytes())
        pairs = judge.match_answers(dataset, run)
        if run.input_file != path.name or len(pairs) != 2 * len(batch.pairs):
            raise ValueError("已有回答的来源或数量与生成输入不一致")
        for case, row in pairs:
            pair = batch.pairs.get(case.id)
            if not pair or row.messages != runner.build_messages(getattr(pair, row.group)):
                raise ValueError(f"已有回答的消息与当前输入或提示词不一致：{case.id} / {row.group}")

        # 任一旧裁判文件错配时，在启动剩余的付费评阅之前停止。
        records = report.index_rows(run.model_dump(by_alias=True), answers.name)
        source = {"sourceFile": answers.name, "split": run.split, "corpusVersion": run.corpus_version}
        for target in cached:
            review = json.loads(target.read_bytes())
            if review.get("dataset", dataset_path.name) != dataset_path.name:
                raise ValueError(f"{target.name} 与当前题集不一致")
            report.index_review(review, target.name, source, records)


def run_stage(label: str, entry: Callable, args: list[str], output: Path, preview: bool) -> None:
    """按给定参数运行一个阶段；预览或输出已存在时跳过调用，保留已落盘的部分结果。"""
    print(f"{label}：{'复用' if output.is_file() else '待生成'} {output.name}", flush=True)
    if preview or output.is_file():
        return
    try:
        entry([*args, "--output", str(output)])
    except SystemExit as exc:
        # 各阶段会先写出逐条错误再返回 1。只有这种情况可以继续，参数或运行错误必须停止。
        if exc.code != 1 or not output.is_file():
            raise
        print(f"{label}有未完成记录，继续评测其余回答。", flush=True)


def main(argv: list[str] | None = None) -> None:
    """按指定批次执行完整生成评测，默认使用完整开发集；--preview 只检查文件并展示计划。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", nargs="?", type=Path, default=DEFAULT_INPUT, help="生成输入文件，缺失时自动准备")
    parser.add_argument("--dataset", type=Path, default=DATASETS_DIR / "dev-workpilot.json", help="评测题集")
    parser.add_argument("--run", type=Path, help="首次准备输入时使用的检索排名")
    parser.add_argument("--preview", action="store_true", help="只查看执行计划，不访问数据库或调用模型")
    parser.add_argument("--retry-failed", action="store_true", help="只补评失败的裁判记录，不重新生成回答")
    parser.add_argument("--rejudge", action="store_true", help="复用原回答和切题判断，另存新版要点与忠实度评阅")
    args = parser.parse_args(argv)
    path = args.path
    ranking = args.run or OUTPUTS_DIR / f"{args.dataset.stem}-retrieval.json"
    answers = path.with_name(f"{path.stem}-answers.json")
    versions = review_versions(args.rejudge)
    facts = versions["facts"].rsplit("-", 1)[-1]
    faith = versions["faithfulness"].rsplit("-", 1)[-1]
    folder = path.parent / f"{path.stem}-rejudge" if args.rejudge else path.parent
    output = folder / f"{path.stem}-report.json"
    previous = latest_file(answers, output.name) if args.rejudge else None
    relevance = path.with_name(f"{path.stem}-relevancy.json")
    if args.rejudge:
        # 缺少原始材料时直接停止，不能意外调用生成模型或重跑切题裁判。
        relevance = latest_file(answers, relevance.name)
        if not all(p.is_file() for p in (path, answers, previous, relevance)):
            parser.error("复评需要原输入、原回答、汇总报告和切题评阅，请先完成普通流程")
    dataset_args = ["--dataset", str(args.dataset)]
    # 新模型只参与这两类裁判，不传给回答采集和切题评阅。
    model_args = ["--model", DEFAULT_JUDGE_MODEL] if args.rejudge else []
    reviews = {
        "facts": (judge.main, [*dataset_args, "--version", facts, *model_args],
                  folder / f"{path.stem}-facts-{facts}.json"),
        "faithfulness": (faithfulness.main, ["--version", faith, *model_args],
                         folder / faithfulness_path(answers, faith).name),
        "relevancy": (relevancy.main, dataset_args, relevance),
    }

    # 已有下游结果但上游文件丢失时，不能重新生成一批不同的回答与旧判断拼接。
    paths = {name: target for name, (_, _, target) in reviews.items()}
    cached = [target for target in paths.values() if target.is_file()]
    if output.exists() and len(cached) != len(reviews):
        parser.error("已有汇总报告但缺少裁判文件，请恢复原文件或换一个批次路径")
    if cached and not answers.is_file():
        parser.error("已有裁判结果但缺少原始回答，不能用新回答续跑")
    if answers.exists() and not path.is_file():
        parser.error("已有回答但缺少对应的输入文件，请先恢复原输入")
    try:
        if previous:
            check_batch(path, args.dataset, answers, args.run, [previous, *cached])
            print(f"复用原回答，比较基准：{previous}")
            print(f"要点 {facts}、忠实度 {faith} 裁判：{DEFAULT_JUDGE_MODEL}")
            for name, target in paths.items():
                if not target.is_file():
                    continue
                review = json.loads(target.read_bytes())
                if review["judgePromptVersion"] != versions[name]:
                    raise ValueError(f"裁判版本不一致，不能复用：{target.name}")
                if name == "relevancy":
                    print(f"切题判断：复用 {review['judgeModel']} 的评阅结果")
                else:
                    check_judge_model(review, target, rejudge=True)
        if args.retry_failed:
            if not answers.is_file() or len(cached) != len(reviews):
                parser.error("补评需要已有回答和三份裁判文件，缺少整个阶段时请先运行普通流程")
            if not previous:
                check_batch(path, args.dataset, answers, args.run, cached)
            retry_failed(answers, args.dataset, paths, output, preview=args.preview, previous_report=previous)
            return
        if not previous:
            run_stage("[1/6] 准备输入", inputs.main, [str(args.dataset), "--run", str(ranking)], path, args.preview)
            if path.is_file():
                check_batch(path, args.dataset, answers, args.run, cached)
            run_stage("[2/6] 采集回答", runner.main, [str(path)], answers, args.preview)
        total = 3 if previous else 6
        for index, (name, (entry, extra, target)) in enumerate(reviews.items(), start=1 if previous else 3):
            if previous and name == "relevancy":
                continue
            label = f"[{index}/{total}] {report.JUDGES[name]}"
            run_stage(label, entry, [str(answers), *extra], target, args.preview)

        # 汇总不调用模型。每次都重算，沿用原评分程序对失败、漏评和未配对题的处理。
        print(f"[{total}/{total}] 汇总报告：{output}", flush=True)
        if not args.preview:
            merge = [str(answers), "--output", str(output)]
            for name, target in paths.items():
                merge.extend([f"--{name}", str(target)])
            report.main(merge, reuse=True, previous=previous)
    except (OSError, KeyError, ValueError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
