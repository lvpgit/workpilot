"""把一次评分结果整理成可复核的逐题报告，输出 Markdown 和保留原始精度的 JSON。"""

from __future__ import annotations

import json
from collections import defaultdict
from html import escape
from pathlib import Path
from typing import TYPE_CHECKING

from evaluation.rag.core.dataset import RagDataset
from evaluation.rag.retrieval.metrics import average_scores, top_k_ids
from evaluation.rag.retrieval.runner import RetrievalRun

if TYPE_CHECKING:
    from evaluation.rag.retrieval.evaluator import EvaluationResult


def _review_reasons(case: dict, same_k: bool) -> list[str]:
    """根据单题结果列出需复核的原因，只有截断位置相同时才比较原始和最终排名。"""
    if case["missingRanking"]:
        return ["缺少采集记录"]
    stages = case["stages"]
    raw = stages["raw"]["scores"]
    final = stages["final"]["scores"]
    reasons = []
    if case["rerankFallback"]:
        reasons.append("重排回退")
    if any(stage["unknownChunkIds"] for stage in stages.values()):
        reasons.append("评分范围内有语料外片段")
    if not final["Hit"]:
        reasons.append("最终未命中")
    elif final["EvidenceCoverage"] < 1:
        reasons.append("最终证据不全")
    if same_k and not case["rerankFallback"]:
        if final["EvidenceCoverage"] < raw["EvidenceCoverage"]:
            reasons.append("证据覆盖率下降")
        if final["nDCG"] < raw["nDCG"]:
            reasons.append("nDCG 下降")
    return reasons


def build_report(dataset: RagDataset, run: RetrievalRun, result: EvaluationResult) -> dict:
    """将题集、采集记录和同一次评分结果按题号合并，返回两种报告共用的数据。"""
    records = {row.case_id: row for row in run.results}
    unknown = set(result.unknown_chunk_ids)
    by_type = defaultdict(list)
    cases = []
    excluded = {}
    same_k = result.stages["raw"].k == result.stages["final"].k
    for case in dataset.cases:
        if case.gold.expected_action != "answer":
            excluded[case.id] = case.gold.expected_action
            continue
        if case.id in result.pending:
            continue

        row = records.get(case.id)
        by_type[case.case_type].append(case.id)
        groups = result.fact_groups[case.id]
        stages = {}
        for name, stage in result.stages.items():
            # 与指标函数共用去重、截断规则，避免把第 K 名以外的证据误算为已覆盖。
            ranking = getattr(row, f"{name}_ranking") if row else []
            ids = top_k_ids(ranking, stage.k)
            chunk_ids = [int(cid) for cid in ids]
            stages[name] = {
                "ranking": chunk_ids,
                "unknownChunkIds": [cid for cid in chunk_ids if cid in unknown],
                "missingFacts": [
                    fact.fact for fact, group in zip(case.gold.required_facts, groups, strict=True)
                    if group.isdisjoint(ids)
                ],
                "scores": stage.by_case[case.id],
            }
        detail = {
            "caseId": case.id, "caseType": case.case_type, "question": case.input.question,
            "latencyMs": row.latency_ms if row else None,
            "missingRanking": row is None, "rerankFallback": bool(row and row.rerank_fallback),
            "stages": stages,
        }
        detail["reviewReasons"] = _review_reasons(detail, same_k)
        cases.append(detail)

    # 每个题型只统计可评题；缺排名的可评题已在 Evaluator 中按零分计算。
    summary = {}
    for name, stage in result.stages.items():
        summary[name] = {
            "k": stage.k,
            "averages": stage.averages,
            "byType": {
                kind: {"count": len(ids), "averages": average_scores([stage.by_case[i] for i in ids])}
                for kind, ids in by_type.items()
            },
        }
    return {
        "run": run.model_dump(by_alias=True, exclude={"results"}),
        "total": len(dataset.cases), "scored": len(cases),
        "stages": summary, "cases": cases,
        "pending": result.pending, "excluded": excluded,
        "missingRankings": result.missing_rankings, "fallbackCases": result.fallback_cases,
        "unknownChunkIds": result.unknown_chunk_ids,
    }


def _cell(value: str) -> str:
    """将题集中的多行文字转成单个 Markdown 表格单元格，避免破坏列结构。"""
    return escape(" ".join(value.splitlines())).replace("|", "&#124;")


def _scores(values: dict[str, float]) -> str:
    """把单题或宏平均的六个指标按统一列顺序显示，仅在展示时舍入。"""
    hit = values["HitRate"] if "HitRate" in values else values["Hit"]
    rr = values["MRR"] if "MRR" in values else values["RR"]
    return (f"{hit:.1%} | {values['Precision']:.1%} | {values['Recall']:.1%} | "
            f"{rr:.3f} | {values['nDCG']:.3f} | {values['EvidenceCoverage']:.1%}")


def render_markdown(report: dict) -> str:
    """从报告数据生成中文 Markdown，先看整体和题型差异，再定位异常与缺失要点。"""
    run = report["run"]
    strategy = "混合" if run["hybridEnabled"] else "稠密"
    if run.get("sparseOnly"):
        strategy = "稀疏"
    lines = [
        "# WorkPilot 检索评测报告", "",
        f"题集：{_cell(run['split'])} / {_cell(run['corpusVersion'])}。共 {report['total']} 题，"
        f"可评 {report['scored']} 题，待复核 {len(report['pending'])} 题，非回答题 {len(report['excluded'])} 题。",
        "",
        f"集合：{_cell(run['collection'])}。{strategy}检索，"
        f"召回上限 {run['topK']}，重排：{_cell(run['rerankProvider'] or '未启用')}。", "",
    ]
    if report["unknownChunkIds"]:
        lines.extend([
            f"> **语料需核对**：采集排名中的 {report['unknownChunkIds']} 不在当前生效语料中。"
            "保留原位置，按未标注处理。逐题表仅标记进入对应 Top-K 的异常 ID。", "",
        ])
    if report["pending"]:
        lines.extend(["待复核题及未定位的证据（不计分）：", ""])
        for case_id, keys in report["pending"].items():
            lines.append(f"- {_cell(case_id)}：{_cell('、'.join(keys))}")
        lines.append("")

    lines.extend([
        "## 总体与题型对比", "",
        "| 阶段 | 题型 | 题数 | Hit Rate | Precision | Recall | MRR | nDCG | 证据覆盖率 |",
        "|---|---|---:|---:|---:|---:|---:|---:|---:|",
    ])
    labels = {"raw": "原始召回", "filtered": "过滤后", "final": "最终结果"}
    for name, stage in report["stages"].items():
        label = f"{labels[name]}@{stage['k']}"
        lines.append(f"| {label} | **全部** | {report['scored']} | {_scores(stage['averages'])} |")
        for kind, group in stage["byType"].items():
            lines.append(f"| {label} | {_cell(kind)} | {group['count']} | {_scores(group['averages'])} |")

    review = [case for case in report["cases"] if case["reviewReasons"]]
    if review:
        lines.extend(["", "## 重点复核", ""])
        for case in review:
            lines.append(f"- {_cell(case['caseId'])}：{'；'.join(case['reviewReasons'])}")

    lines.extend(["", "## 逐题检查"])
    for case in report["cases"]:
        lines.extend(["", f"### {_cell(case['caseId'])} · {_cell(case['caseType'])}", "",
                      _cell(case["question"]), ""])
        if case["missingRanking"]:
            lines.extend(["**缺少采集记录，按零分计入平均。**", ""])
        if case["rerankFallback"]:
            lines.extend(["**重排失败，最终结果为回退排名。**", ""])
        lines.extend([
            "| 阶段 | 片段排名 | Hit | Precision | Recall | RR | nDCG | 证据覆盖率 | 缺失要点 | 语料外 ID |",
            "|---|---|---:|---:|---:|---:|---:|---:|---|---|",
        ])
        for name, detail in case["stages"].items():
            k = report["stages"][name]["k"]
            missing = _cell("；".join(detail["missingFacts"])) or "无"
            lines.append(f"| {labels[name]}@{k} | {detail['ranking']} | {_scores(detail['scores'])} | "
                         f"{missing} | {detail['unknownChunkIds'] or '无'} |")
    return "\n".join(lines) + "\n"


def write_report(
    dataset: RagDataset, run: RetrievalRun, result: EvaluationResult, run_path: Path, output_dir: Path
) -> tuple[Path, Path]:
    """根据排名文件名和各阶段 K 保存两种报告，返回 Markdown、JSON 路径。"""
    report = build_report(dataset, run, result)
    limits = [str(stage.k) for stage in result.stages.values()]
    cutoff = limits[0] if len(set(limits)) == 1 else "-".join(limits)
    stem = f"{run_path.stem}-k{cutoff}-report"
    output_dir.mkdir(parents=True, exist_ok=True)
    markdown = output_dir / f"{stem}.md"
    data = output_dir / f"{stem}.json"
    markdown.write_text(render_markdown(report), encoding="utf-8")
    data.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    return markdown, data
