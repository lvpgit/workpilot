"""分别检查忠实度裁判能否拆出独立陈述、能否根据资料正确核验固定陈述。"""

import argparse
import json
from collections.abc import Callable
from pathlib import Path
from typing import get_args

from pydantic import Field, TypeAdapter

from app.agent.llm_client import get_llm_model
from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import DatasetModel, Text
from evaluation.rag.generation import CALIBRATION_DIR
from evaluation.rag.generation.faithfulness import (
    Claim, Extraction, SupportVerdict, Verifier,
    extract_claims, prepare_evidence, verification_schema, verify_claims, visible_messages,
)
from evaluation.rag.generation.faithfulness_prompts import DEFAULT_VERSION, ID_VERSIONS, PROMPTS
from evaluation.rag.generation.judge import InvalidJudgment
from evaluation.rag.generation.runner import Messages

DATASET = DATASETS_DIR / "dev-faithfulness-judge.json"


class ExpectedClaim(DatasetModel):
    """用 anchor 定位回答中的陈述，evidenceAnchors 标注应引用的资料短语，均只用于本地对照。"""

    anchor: Text
    claim: Text
    verdict: SupportVerdict
    evidence_anchors: list[Text] = Field(default_factory=list)


class Sample(DatasetModel):
    """保存一份示例回答、作答时可见的消息和本地标注；纯拒答的 expected 为空。"""

    id: Text
    messages: Messages
    answer: Text
    expected: list[ExpectedClaim]


def validate_samples(samples: list[Sample]) -> None:
    """在调用模型前检查整批样本的编号、消息和标注，发现无法对照的样本就报错。"""
    if not samples or len({s.id for s in samples}) != len(samples):
        raise ValueError("校准样本为空或样本编号重复")
    for sample in samples:
        sources = visible_messages(sample.messages)
        for item in sample.expected:
            for phrase in item.evidence_anchors:
                if not any(phrase in source["content"] for source in sources):
                    raise ValueError(f"{sample.id}：预标证据不在可见消息中：{phrase}")
        anchors = [item.anchor for item in sample.expected]
        if len(set(anchors)) != len(anchors) or any(sample.answer.count(a) != 1 for a in anchors):
            raise ValueError(f"{sample.id}：每条标注必须用不同的短语在回答中唯一定位")
        if len({item.claim for item in sample.expected}) != len(sample.expected):
            raise ValueError(f"{sample.id}：预标陈述重复")


def quotes_align(expected: list[ExpectedClaim], claims: list[Claim]) -> bool:
    """检查引文和预标短语是否一一对应，不要求提取顺序相同，也不判定改写的语义。"""
    # 两个短语同时落在一条引文中，可能是两件事被合并了，需要对照原文复查。
    hits = [[item.anchor for item in expected if item.anchor in c.answer_quote] for c in claims]
    return sorted(hits) == sorted([item.anchor] for item in expected)


def calibrate(
    samples: list[Sample], extract: Callable[[Messages], Extraction], verify: Verifier,
    *, version: str = DEFAULT_VERSION,
) -> dict:
    """按指定版本独立测试提取与核验，返回引文对齐、逐条核验和整份有效时的核验统计。"""
    validate_samples(samples)
    results = []
    counts = {label: {"total": 0, "evaluated": 0, "matched": 0} for label in get_args(SupportVerdict)}
    complete = {"total": 0, "evaluated": 0, "matched": 0}
    coverage = {"total": 0, "covered": 0}
    for sample in samples:
        # 第一步只发送示例回答。即使提取失败，也继续测试第二步。
        extracted, aligned, extract_error = [], None, None
        try:
            extracted = extract_claims(sample.answer, extract, version=version)
            aligned = quotes_align(sample.expected, extracted)
        except Exception as exc:
            extract_error = str(exc) if isinstance(exc, InvalidJudgment) else type(exc).__name__

        # 第二步始终使用固定陈述，避免把漏提、合并等提取问题算成核验错误。
        fixed = [Claim(claim=item.claim, answer_quote=item.anchor) for item in sample.expected]
        checks, verify_error = [], None
        try:
            checks = verify_claims(
                fixed, visible_messages(sample.messages), verify, version=version, allow_partial=version != "v1",
            )
        except Exception as exc:
            verify_error = str(exc) if isinstance(exc, InvalidJudgment) else type(exc).__name__

        # 编号对齐后，单条引文有误只排除该条。不能把校验失败当作判错。
        for item in sample.expected:
            counts[item.verdict]["total"] += 1
            coverage["total"] += bool(item.evidence_anchors)
        complete["total"] += len(sample.expected)
        if verify_error is None:
            for item, check in zip(sample.expected, checks, strict=True):
                check["expectedVerdict"] = item.verdict
                if check.get("error"):
                    continue
                counts[item.verdict]["evaluated"] += 1
                counts[item.verdict]["matched"] += check["verdict"] == item.verdict
                # 编号有效不代表引用正确。检查应引用的短语是否齐全，不改变裁判的原始判定。
                if item.evidence_anchors:
                    check["missingEvidence"] = [
                        phrase for phrase in item.evidence_anchors
                        if not any(phrase in ref["quote"] for ref in check["evidence"])
                    ]
                    coverage["covered"] += not check["missingEvidence"]
            # 同一批返回值再按 V1 规则算一遍，避免把统计方式的变化当作裁判能力提升。
            if not any(c.get("error") for c in checks):
                complete["evaluated"] += len(checks)
                complete["matched"] += sum(c["verdict"] == c["expectedVerdict"] for c in checks)
        results.append({
            "id": sample.id, "answer": sample.answer, "anchors": [item.anchor for item in sample.expected],
            "extracted": [item.model_dump(by_alias=True) for item in extracted],
            "quotesAligned": aligned, "extractionError": extract_error,
            "checks": checks, "verificationError": verify_error,
        })
        status = extract_error or ("引文对齐" if aligned else "引文待复查")
        judgments = [c.get("error") or c["verdict"] for c in checks]
        print(f"{sample.id}：{status}，核验 {verify_error or judgments}", flush=True)

    extraction = {
        "total": len(samples), "evaluated": sum(r["extractionError"] is None for r in results),
        "aligned": sum(r["quotesAligned"] is True for r in results),
    }
    verification = {key: sum(row[key] for row in counts.values()) for key in ("total", "evaluated", "matched")}
    return {
        "extraction": extraction, "verification": verification, "completeVerification": complete,
        "evidenceCoverage": coverage, "byVerdict": counts, "results": results,
    }


def main() -> None:
    """读取校准集，按命令行参数离线预览或用当前模型评阅，并另存校准报告。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", choices=PROMPTS, default=DEFAULT_VERSION, help="裁判版本，默认 %(default)s")
    parser.add_argument("--preview", action="store_true", help="只展示样本和预期标签，不调用裁判")
    parser.add_argument("--output", type=Path, help="另存校准报告，不覆盖已有文件")
    args = parser.parse_args()
    output = args.output or CALIBRATION_DIR / f"faithfulness-calibration-{args.version}.json"
    samples = TypeAdapter(list[Sample]).validate_json(DATASET.read_bytes())
    if args.preview:
        validate_samples(samples)
        for sample in samples:
            print(f"{sample.id}：{sample.answer}")
            if args.version in ID_VERSIONS:
                context, _ = prepare_evidence(visible_messages(sample.messages), args.version)
                for candidate in context["candidates"]:
                    print(f"  证据 {candidate['id']}：{candidate['text']}")
            for item in sample.expected:
                print(f"  {item.claim} -> {item.verdict}")
        return
    if output.exists():
        parser.error(f"文件已存在，请用 --output 指定新文件：{output}")
    output.parent.mkdir(parents=True, exist_ok=True)
    model = get_llm_model()
    report = calibrate(
        samples, model.with_structured_output(Extraction).invoke,
        model.with_structured_output(verification_schema(args.version)).invoke, version=args.version,
    )
    with output.open("x", encoding="utf-8") as file:
        json.dump({"dataset": DATASET.name, "judgeProvider": config.llm_provider, "judgeModel": config.llm_model,
                   "judgePromptVersion": f"faithfulness-{args.version}", **report}, file, ensure_ascii=False, indent=2)
    extraction, verification = report["extraction"], report["verification"]
    print(f"提取有效 {extraction['evaluated']}/{extraction['total']} 份，其中引文对齐 {extraction['aligned']} 份")
    print(f"核验有效 {verification['evaluated']}/{verification['total']} 条，其中判断一致 {verification['matched']} 条")
    complete = report["completeVerification"]
    print(f"按 V1 整份校验规则：有效 {complete['evaluated']}/{complete['total']} 条，其中一致 {complete['matched']} 条")
    coverage = report["evidenceCoverage"]
    print(f"引用覆盖全部预标证据的陈述：{coverage['covered']}/{coverage['total']} 条")
    print(f"结果：{output}")
    if any(stage["evaluated"] < stage["total"] for stage in (extraction, verification)):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
