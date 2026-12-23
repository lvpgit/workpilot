"""一次运行文本 RAG 评测，重复执行同一命令只补未完成的题目。"""

import argparse
import json
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
from hashlib import sha256
from pathlib import Path

from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import RagDataset, load_dataset
from evaluation.rag.core.evidence_mapper import build_fact_groups, find_chunk_ids
from evaluation.rag.e2e.report import evaluate, render_report, summarize
from evaluation.rag.e2e.runner import run_case, save_json
from evaluation.rag.generation import DEFAULT_JUDGE_MODEL


def settings(dataset: RagDataset) -> dict:
    """记录题集和影响结果的配置，续跑时检查一致性，不保存密钥、地址和连接信息。"""
    keys = {"llm_provider", "llm_model", "embedding_provider", "embedding_model",
            "sparse_embedding_model", "qdrant_collection"}
    keys.update(k for k in type(config).model_fields if k.startswith(("rag_", "AGENT_CONTEXT_")))
    return {
        "datasetHash": sha256(dataset.model_dump_json().encode()).hexdigest(),
        "split": dataset.split, "corpusVersion": dataset.corpus_version,
        "config": config.model_dump(include=keys, mode="json"),
        "judge": DEFAULT_JUDGE_MODEL, "versions": "text-v1 / facts-v3 / faithfulness-v4 / relevancy-v1 / abstain-v1",
    }


def prepare_evidence(dataset: RagDataset, folder: Path, options: dict) -> dict:
    """在模型调用前核对生效语料，保存评分用的证据映射，避免续跑时混入别的文档版本。"""
    from evaluation.rag.core.corpus import load_corpus

    corpus = load_corpus()
    digest = sha256()
    for chunk in corpus:
        digest.update(chunk.model_dump_json().encode())
    matches = {key: find_chunk_ids(item, corpus) for key, item in dataset.evidence.items()}
    groups, missing = build_fact_groups(dataset, matches)
    if missing:
        raise ValueError(f"生效语料中缺少标注证据，请先核对知识库：{missing}")
    manifest = folder / "batch.json"
    data = {"settings": options, "corpusHash": digest.hexdigest(), "matches": matches}
    if manifest.exists():
        if json.loads(manifest.read_bytes()) != data:
            raise ValueError("语料、题集或配置有变，请用 --output-dir 指定新目录")
    else:
        (folder / "cases").mkdir(parents=True, exist_ok=True)
        save_json(manifest, data)
    return groups


def execute(dataset: RagDataset, folder: Path, workers: int, preview: bool) -> int:
    """先检查整批题目和进度，再并发补齐问答和评阅，输出报告并返回未完成题数。"""
    counts = Counter(case.gold.expected_action for case in dataset.cases)
    if set(counts) - {"answer", "abstain"}:
        raise ValueError("本入口只评测 answer 和 abstain 题；其他路由请用路由评测")
    options = settings(dataset)
    manifest = folder / "batch.json"
    if manifest.exists() and json.loads(manifest.read_bytes())["settings"] != options:
        raise ValueError("题集或配置有变，请用 --output-dir 指定新目录")

    # 1. 先校验所有本地进度，预览到此为止，不连接数据库、向量库或模型。
    rows, pending = {}, []
    for number, case in enumerate(dataset.cases, 1):
        path = folder / "cases" / f"{number:03}.json"
        row = json.loads(path.read_bytes()) if path.exists() else {"caseId": case.id}
        if row["caseId"] != case.id or (path.exists() and not manifest.exists()):
            raise ValueError(f"单题记录与批次不匹配：{path}")
        rows[case.id] = row
        if not row.get("completed"):
            pending.append((case, path, row))
    total = len(rows)
    print(f"可回答 {counts['answer']} 题，无答案 {counts['abstain']} 题；待执行 {len(pending)}/{total}，并发 {workers}")
    print(f"回答和切题：{config.llm_model}；要点、忠实度和拒答：{DEFAULT_JUDGE_MODEL}；目录：{folder}", flush=True)
    if preview:
        return 0

    # 2. 一道题只交给一个线程。已完成批次可直接离线重建汇总。
    if pending:
        groups = prepare_evidence(dataset, folder, options)
        with ThreadPoolExecutor(max_workers=workers) as pool:
            futures = [pool.submit(run_case, *args) for args in pending]
            try:
                for n, future in enumerate(as_completed(futures), total - len(pending) + 1):
                    row = future.result()
                    print(f"[{n}/{total}] {row['caseId']}：{row.get('error') or '已完成'}", flush=True)
            except BaseException:
                for future in futures:
                    future.cancel()
                raise
    else:
        groups, _ = build_fact_groups(dataset, json.loads(manifest.read_bytes())["matches"])

    # 3. 按题集顺序汇总，避免并发完成顺序改变报告或单题链接。
    results = [evaluate(c, rows[c.id], groups.get(c.id, [])) for c in dataset.cases]
    summary = summarize(results)
    save_json(folder / "report.json", {"settings": options, "summary": summary, "results": results})
    report = render_report(summary, results)
    (folder / "report.md").write_text(report, encoding="utf-8")
    print(report)
    return total - summary["completed"]


def main(argv: list[str] | None = None) -> None:
    """解析题集、输出目录和并发数，未完成时以非零状态退出，提示原命令续跑。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", type=Path, default=DATASETS_DIR / "dev-workpilot.json")
    parser.add_argument("--output-dir", type=Path, help="单次实验目录，换目录可重新采集")
    parser.add_argument("--workers", type=int, choices=range(1, 9), default=3, help="同时执行的题数")
    parser.add_argument("--preview", action="store_true", help="只检查题集、配置和本地进度")
    args = parser.parse_args(argv)
    folder = args.output_dir or OUTPUTS_DIR / "e2e" / args.dataset.stem
    try:
        remaining = execute(load_dataset(args.dataset), folder, args.workers, args.preview)
    except (OSError, KeyError, ValueError) as exc:
        parser.error(str(exc))
    if remaining:
        print(f"还有 {remaining} 题未完成，用原命令继续即可。")
        raise SystemExit(1)


if __name__ == "__main__":
    main()
