"""评测信息来源路由。只运行决策，不查库、不调用业务工具，也不生成回答。"""

import argparse
import json
from collections import Counter
from pathlib import Path
from typing import Literal, get_args

from pydantic import Field, StrictBool, model_validator
from sklearn.metrics import accuracy_score, confusion_matrix, precision_recall_fscore_support

from app.agent.nodes import SourceRouteDecision, match_route_rule, route_with_details
from app.agent.state import add_conversation_turns
from app.config import config
from app.schemas import AgentChatRequest, KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.dataset import DatasetModel, QueryInput, Text

DEFAULT_DATASET = DATASETS_DIR / "dev-routing.json"
Route = Literal["rag", "multimodal", "both", "reuse_recent", "tool", "direct"]
ROUTES = get_args(Route)
SEARCH = ("rag", "both")
Mode = Literal["rules", "baseline", "probe"]


class Snippet(DatasetModel):
    """模拟上一轮检索留下的可见证据，不带本题的相关性标签。"""

    document: Text
    content: Text


class RouteInput(QueryInput):
    """路由器能看到的问题、历史对话和最近知识片段。"""

    recent_knowledge: list[Snippet] = Field(default_factory=list)


class RouteGold(DatasetModel):
    """标注目标来源；工具名和是否值得改写仅在对应任务中评分。"""

    route: Route
    tool_hint: Text | None = None
    should_rewrite: StrictBool | None = None


class RouteCase(DatasetModel):
    """把路由输入和评分依据隔离，题号也不能进入提示词。"""

    id: Text
    input: RouteInput
    gold: RouteGold

    @model_validator(mode="after")
    def check_labels(self) -> "RouteCase":
        """拒绝缺少复用证据或与目标路由矛盾的附加标注。"""
        if self.gold.route == "reuse_recent" and not self.input.recent_knowledge:
            raise ValueError("复用题必须提供最近知识片段")
        if (self.gold.route == "tool") != (self.gold.tool_hint is not None):
            raise ValueError("只有工具题需要且必须标注 toolHint")
        if self.gold.should_rewrite is not None and self.gold.route not in SEARCH:
            raise ValueError("仅新查知识库的题可标注 shouldRewrite")
        return self


class RoutingDataset(DatasetModel):
    """管理独立的路由题集，不要求存在向量索引或 Chunk ID。"""

    cases: list[RouteCase] = Field(min_length=1)

    @model_validator(mode="after")
    def check_ids(self) -> "RoutingDataset":
        """保证多组实验可以按唯一题号对齐。"""
        if len({case.id for case in self.cases}) != len(self.cases):
            raise ValueError("路由题目 ID 重复")
        return self


class ProbeDecision(SourceRouteDecision):
    """仅在对照实验中，让路由模型在同一次响应里附带改写建议。"""

    should_rewrite: StrictBool = Field(description=(
        "仅当 route 为 rag 或 both，且需要结合历史补全指代、省略，或把模糊口语转为"
        "明确的业务检索词时为 true。可独立检索的明确问题为 false，不因存在历史就改写。"
    ))


class Prediction(DatasetModel):
    """区分原始建议和最终生效状态，按后者评分。"""

    origin: Literal["rule", "llm", "fallback"]
    raw_route: Route | None
    route: Route
    should_retrieve: bool
    tool_hint: str | None
    reason: str
    should_rewrite: bool | None = None


class Record(DatasetModel):
    """逐题保存结果；只跑规则时未命中的题没有预测，不能当作直接回答。"""

    id: str
    question: str
    expected: RouteGold
    actual: Prediction | None


def predict(item: RouteInput, mode: Mode) -> Prediction | None:
    """重建路由节点输入；规则模式在未命中时停止，其余模式走线上同一决策逻辑。"""
    if mode == "rules":
        result = match_route_rule(item.question, has_recent_knowledge=bool(item.recent_knowledge))
        if result is None:
            return None
    else:
        history = add_conversation_turns([], [turn.model_dump() for turn in item.history])
        snippets = [
            KnowledgeContextItem(document_title=s.document.removesuffix(".md"), file_name=s.document, content=s.content)
            for s in item.recent_knowledge
        ]
        result = route_with_details({
            "request": AgentChatRequest(conversation_id="routing-evaluation", message=item.question),
            "conversation_history": history,
            "recent_knowledge_context": snippets,
        }, ProbeDecision if mode == "probe" else SourceRouteDecision)

    decision, state = result.decision, result.update
    if result.origin == "llm" and decision is None:
        raise ValueError("模型未返回结构化路由结果")
    return Prediction(
        origin=result.origin, raw_route=decision.route if decision else None,
        route=state["source_route"], should_retrieve=state["should_retrieve"],
        tool_hint=state["tool_hint"], reason=state["retrieval_reason"],
        should_rewrite=decision.should_rewrite if isinstance(decision, ProbeDecision) else None,
    )


def binary_report(expected: list[bool], actual: list[bool]) -> str:
    """把二分类混淆矩阵转换为命中、漏判、误判和正确跳过的次数及指标。"""
    if not expected:
        return "无可评分样本。"
    tn, fp, fn, tp = confusion_matrix(expected, actual, labels=[False, True]).ravel()
    p, r, f1, _ = precision_recall_fscore_support(expected, actual, average="binary", zero_division=0)
    return (f"TP={tp}，FN={fn}，FP={fp}，TN={tn}。"
            f"Precision={p:.1%}，Recall={r:.1%}，F1={f1:.1%}。")


def build_report(records: list[Record], mode: Mode) -> str:
    """按生效路由统计六分类、知识库二分类和可选的改写判断，列出需复查的题目。"""
    rows = [row for row in records if row.actual is not None]
    origins = Counter(row.actual.origin for row in rows)
    lines = [
        f"# 检索路由评测（{mode}）", "",
        f"覆盖 {len(rows)}/{len(records)} 题：规则 {origins['rule']}，模型 {origins['llm']}，"
        f"异常回退 {origins['fallback']}。最近片段复用开关：{config.rag_context_reuse_enabled}。",
    ]
    if mode == "rules":
        lines.append("只统计规则命中的题，不能视为完整链路准确率。")
    if origins["fallback"]:
        lines.append("注意：异常回退按实际查库行为计分，不代表模型判断；请排查异常后再比较。")
    if not rows:
        return "\n".join(lines)

    expected = [row.expected.route for row in rows]
    actual = [row.actual.route for row in rows]
    matrix = confusion_matrix(expected, actual, labels=ROUTES)
    p, r, f1, support = precision_recall_fscore_support(expected, actual, labels=ROUTES, zero_division=0)
    lines.extend([
        "", "## 信息来源", "",
        f"准确率 {accuracy_score(expected, actual):.1%}，Macro-F1 {f1[support > 0].mean():.1%}"
        "（仅平均有标注样本的类别，零分母按 0 计）。", "",
        "| 预期 / 实际 | " + " | ".join(ROUTES) + " | Precision | Recall | F1 |",
        "|" + "---|" * (len(ROUTES) + 4),
    ])
    for i, route in enumerate(ROUTES):
        counts = " | ".join(map(str, matrix[i]))
        lines.append(f"| {route} | {counts} | {p[i]:.1%} | {r[i]:.1%} | {f1[i]:.1%} |")
    lines.extend([
        "", "## 是否新查文本知识库", "",
        binary_report([route in SEARCH for route in expected], [row.actual.should_retrieve for row in rows]),
    ])
    tools = [row for row in rows if row.expected.route == "tool"]
    if tools:
        correct = sum(row.expected.tool_hint == row.actual.tool_hint for row in tools)
        lines.append(f"\n工具题建议名称正确 {correct}/{len(tools)}，不代表实际调用成功。")

    # 规则命中、异常回退、错分到不查库的题均无可用改写判断，不拿 False 填充。
    labeled = [row for row in rows if row.expected.should_rewrite is not None]
    judged = [row for row in labeled if row.actual.should_retrieve and row.actual.should_rewrite is not None]
    if mode == "probe":
        lines.extend([
            "", "## 是否建议改写", "", f"有效判断 {len(judged)}/{len(labeled)}。",
            binary_report([row.expected.should_rewrite for row in judged], [row.actual.should_rewrite for row in judged]),
        ])
    lines.extend(["", "## 需复查（预期 → 实际）", ""])
    for row in rows:
        gold, pred = row.expected, row.actual
        issues = []
        if gold.route != pred.route:
            issues.append(f"{gold.route} → {pred.route}")
        if gold.route == pred.route == "tool" and gold.tool_hint != pred.tool_hint:
            issues.append(f"{gold.tool_hint} → {pred.tool_hint}")
        if row in judged and gold.should_rewrite != pred.should_rewrite:
            issues.append(f"改写 {gold.should_rewrite} → {pred.should_rewrite}")
        if pred.origin == "fallback":
            issues.append(pred.reason)
        if issues:
            lines.append(f"- {row.id}（{pred.origin}）：{'；'.join(issues)}。{row.question}")
    return "\n".join(lines)


def main() -> None:
    """运行一组路由实验，按模式分别保存逐题结果和可读报告。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", type=Path, default=DEFAULT_DATASET)
    parser.add_argument("--output-dir", type=Path, help="实验根目录，下分 rules、baseline、probe")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--rules-only", action="store_true", help="只跑规则，不访问模型")
    group.add_argument("--probe-rewrite", action="store_true", help="额外预测是否需要改写，不执行改写")
    args = parser.parse_args()
    mode = "rules" if args.rules_only else "probe" if args.probe_rewrite else "baseline"
    dataset = RoutingDataset.model_validate_json(args.dataset.read_text(encoding="utf-8"))
    records = []
    for index, case in enumerate(dataset.cases, 1):
        actual = predict(case.input, mode)
        records.append(Record(id=case.id, question=case.input.question, expected=case.gold, actual=actual))
        if mode != "rules":
            print(f"[{index}/{len(dataset.cases)}] {case.id}: {actual.route} ({actual.origin})", flush=True)

    root = args.output_dir or Path(__file__).parent / "outputs" / args.dataset.stem
    output = root / mode
    output.mkdir(parents=True, exist_ok=True)
    report = build_report(records, mode)
    details = [row.model_dump(by_alias=True) for row in records]
    (output / "results.json").write_text(json.dumps(details, ensure_ascii=False, indent=2), encoding="utf-8")
    (output / "report.md").write_text(report + "\n", encoding="utf-8")
    print(f"{report}\n\n报告位置：{output}")


if __name__ == "__main__":
    main()
