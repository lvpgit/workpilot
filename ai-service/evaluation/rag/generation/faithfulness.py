"""先从回答提取事实陈述，再用当次可见的消息逐条核验，不读取题集或参考答案。"""

import argparse
import json
import re
from collections.abc import Callable
from pathlib import Path
from typing import Literal

from pydantic import StrictInt, ValidationError

from app.agent.llm_client import get_llm_model
from app.config import config
from evaluation.rag.core.dataset import DatasetModel
from evaluation.rag.generation import SAMPLE_ANSWERS, faithfulness_path
from evaluation.rag.generation.faithfulness_prompts import DEFAULT_VERSION, ID_VERSIONS, PROMPTS
from evaluation.rag.generation.judge import InvalidJudgment
from evaluation.rag.generation.metrics import faithfulness
from evaluation.rag.generation.quotes import match_answer_quote
from evaluation.rag.generation.runner import GenerationRecord, GenerationRun, Messages

SupportVerdict = Literal["supported", "contradicted", "insufficient"]


class Claim(DatasetModel):
    """保存一条独立陈述及其在待评回答中的原文。"""

    claim: str
    answer_quote: str


class Extraction(DatasetModel):
    """限定一次提取返回一份回答的全部陈述，允许没有事实的回答。"""

    claims: list[Claim]


class EvidenceQuote(DatasetModel):
    """用从 1 开始的原消息序号和连续引文定位核验依据。"""

    message_index: StrictInt
    quote: str


class Decision(DatasetModel):
    """记录裁判对一条陈述的核验结论、证据和理由。"""

    index: StrictInt
    evidence: list[EvidenceQuote]
    verdict: SupportVerdict
    reason: str


class Verification(DatasetModel):
    """将同一份回答的所有判断放在一次核验请求中返回。"""

    checks: list[Decision]


class IdDecision(DatasetModel):
    """限定 V3 只选择本轮的证据编号，不让裁判生成引文和原消息序号。"""

    index: StrictInt
    verdict: SupportVerdict
    evidence_ids: list[StrictInt]
    reason: str


class IdVerification(DatasetModel):
    """接收 V3 对一份回答中全部事实的判断和证据编号。"""

    checks: list[IdDecision]


Verifier = Callable[[Messages], Verification | IdVerification | dict]


def verification_schema(version: str) -> type[Verification] | type[IdVerification]:
    """按裁判版本选择模型返回结构，确保发起调用和解析结果使用同一份定义。"""
    return IdVerification if version in ID_VERSIONS else Verification


def judge_messages(prompt: str, data: dict) -> Messages:
    """把当前步骤的指令和待评数据分别放入系统消息与用户消息，返回独立的裁判输入。"""
    return [
        {"role": "system", "content": prompt},
        {"role": "user", "content": json.dumps(data, ensure_ascii=False, indent=2)},
    ]


def extract_claims(
    answer: str, invoke: Callable[[Messages], Extraction], *, version: str = DEFAULT_VERSION,
) -> list[Claim]:
    """按指定版本调用提取模型，只发送原回答，校验引文后返回不重复的事实陈述。"""
    messages = judge_messages(PROMPTS[version].extract, {"answer": answer})
    result = Extraction.model_validate(invoke(messages))
    seen = set()
    for index, item in enumerate(result.claims, start=1):
        # 同一原句可能包含多个事实，因此按陈述而不是按原文去重检查。
        claim = item.claim.strip()
        if not claim or claim in seen:
            raise InvalidJudgment(f"陈述 {index} 为空或重复")
        original = match_answer_quote(answer, item.answer_quote)
        if original is None:
            raise InvalidJudgment(f"陈述 {index} 的引用不是回答中的连续原文：{item.answer_quote[:100]!r}")
        item.answer_quote = original
        seen.add(claim)
    return result.claims


def visible_messages(messages: Messages) -> list[dict]:
    """从采集记录中取出问题、历史和片段，跳过系统指令但保留原消息序号。"""
    sources = [
        {"messageIndex": index, "role": msg["role"], "content": msg["content"]}
        for index, msg in enumerate(messages, start=1)
        if msg.get("role") in ("user", "assistant") and msg.get("content", "").strip()
    ]
    if not sources or sources[-1]["messageIndex"] != len(messages) or sources[-1]["role"] != "user":
        raise InvalidJudgment("采集记录缺少本轮用户消息，无法核验依据")
    return sources


def prepare_evidence(sources: list[dict], version: str) -> tuple[dict, dict[int, EvidenceQuote]]:
    """从当次可见消息构造核验输入，编号模式下同时返回证据 ID 与原文的映射。"""
    if version not in ID_VERSIONS:
        return {"messages": sources}, {}

    candidates = []
    quotes = {}
    for source in sources:
        # 同一条用户消息可能包含问题和多篇文档。按句末和空行划分，保留原文和先后顺序。
        for part in re.split(r"(?<=[。！？])|(?:\r?\n){2,}", source["content"]):
            text = part.strip()
            if not text:
                continue
            key = len(candidates) + 1
            candidates.append({"id": key, "role": source["role"], "text": text})
            quotes[key] = EvidenceQuote(message_index=source["messageIndex"], quote=text)
    return {"candidates": candidates}, quotes


def decision_error(
    check: Decision | IdDecision, texts: dict[int, str], quotes: dict[int, EvidenceQuote],
) -> str | None:
    """用本轮候选表或原消息校验单条判断，返回具体错误，校验通过时返回 None。"""
    if isinstance(check, Decision) and not check.reason.strip():
        return f"陈述 {check.index} 缺少核验理由"
    refs = check.evidence_ids if isinstance(check, IdDecision) else check.evidence
    if check.verdict != "insufficient" and not refs:
        return f"陈述 {check.index} 判为 {check.verdict}，但没有引用证据"
    if isinstance(check, IdDecision):
        if len(set(check.evidence_ids)) != len(check.evidence_ids):
            return f"陈述 {check.index} 重复引用证据 ID"
        unknown = [key for key in check.evidence_ids if key not in quotes]
        if unknown:
            return f"陈述 {check.index} 引用了不存在的证据 ID：{unknown}"
        return None
    for ref in check.evidence:
        location = f"陈述 {check.index} 引用的消息 {ref.message_index}"
        if ref.message_index not in texts:
            return f"{location} 不在可用资料中"
        if not ref.quote.strip():
            return f"{location} 的引文为空"
        if ref.quote not in texts[ref.message_index]:
            return f"{location} 中找不到以下连续原文：{ref.quote[:100]!r}"
    return None


def collect_decisions(
    response: Verification | IdVerification | dict, version: str, expected: set[int], *, recover: bool,
) -> dict[int, Decision | IdDecision | str]:
    """按本次请求的陈述编号整理返回值；正式评阅可逐条记录错误，校准仍严格校验整批编号。"""
    if not recover:
        checks = verification_schema(version).model_validate(response).checks
        if len(checks) != len(expected) or {item.index for item in checks} != expected:
            raise InvalidJudgment("核验结果的编号与提取的陈述不一致")
        return {item.index: item for item in checks}

    # 先定位编号再校验每一条，避免一个非法 verdict 或证据 ID 让同组的有效判断也丢失。
    items = response.get("checks") if isinstance(response, dict) else response.checks
    if not isinstance(items, list):
        raise InvalidJudgment("核验结果缺少判断列表")
    decisions: dict[int, IdDecision | str] = {}
    for item in items:
        raw = item.model_dump(by_alias=True) if isinstance(item, IdDecision) else item
        index = raw.get("index") if isinstance(raw, dict) else None
        if type(index) is not int or index not in expected:
            continue
        if index in decisions:
            decisions[index] = f"陈述 {index} 的编号重复"
            continue
        try:
            # reason 只用于人工复核；判定标签和证据 ID 仍按原来的严格类型校验。
            decisions[index] = IdDecision.model_validate({**raw, "reason": raw.get("reason") or ""})
        except ValidationError as exc:
            field = exc.errors()[0]["loc"][0]
            decisions[index] = f"陈述 {index} 的 {field} 缺失或格式错误"
    return decisions


def verify_claims(
    claims: list[Claim], sources: list[dict], invoke: Verifier,
    *, version: str = DEFAULT_VERSION, allow_partial: bool = False, retry_invalid: bool = False,
    previous: list[dict] | None = None,
) -> list[dict]:
    """按原编号核验陈述并返回判断；从 previous 复用有效项，编号模式可局部重试一次。"""
    if not claims:
        return []
    context, quotes = prepare_evidence(sources, version)
    texts = {source["messageIndex"]: source["content"] for source in sources}
    # False 代表没有依据，仍是有效结论。只有没拿到布尔判断的陈述才需要补评。
    rows = [dict(row) for row in previous] if previous else [{} for _ in claims]
    pending = [i for i, row in enumerate(rows, start=1) if not isinstance(row.get("supported"), bool)]
    recover = retry_invalid and version in ID_VERSIONS
    for attempt in range(2 if recover else 1):
        if not pending:
            break
        # 只重发失败的陈述，沿用原编号和同一份候选表，不给模型看其他判断或原回答。
        items = [{"index": i, "claim": claims[i - 1].claim} for i in pending]
        prompt = PROMPTS[version].verify
        if attempt:
            prompt += f"\n只重新核验这次列出的陈述。保留原 index，不要从 1 重新编号。证据 ID 范围是 1 到 {len(quotes)}。"
        try:
            response = invoke(judge_messages(prompt, {**context, "claims": items}))
            decisions = collect_decisions(response, version, set(pending), recover=recover)
        except Exception as exc:
            if not attempt and not previous:
                raise
            # 重试调用失败也不能丢失首轮成功项，报告中不保存服务端异常原文。
            for i in pending:
                rows[i - 1]["retryError"] = f"重试失败：{type(exc).__name__}"
            break

        failed = []
        for i in pending:
            row = claims[i - 1].model_dump(by_alias=True)
            if attempt:
                row["firstError"] = rows[i - 1]["error"]
            check = decisions.get(i, f"陈述 {i} 缺少有效编号对应的判断")
            if isinstance(check, str):
                error = check
            else:
                row.update(check.model_dump(by_alias=True, exclude={"index"}))
                error = decision_error(check, texts, quotes)
                if not error:
                    row["supported"] = check.verdict == "supported"
                    if isinstance(check, IdDecision):
                        row["evidence"] = [quotes[key].model_dump(by_alias=True) for key in check.evidence_ids]
            if error:
                if not allow_partial and not recover:
                    raise InvalidJudgment(error)
                row["error"] = error
                failed.append(i)
            rows[i - 1] = row
        if not failed:
            break
        pending = failed
    return rows


def review_answer(
    row: GenerationRecord, extract: Callable[[Messages], Extraction], verify: Verifier,
    *, version: str = DEFAULT_VERSION, previous: list[dict] | None = None,
) -> dict:
    """返回单份回答的核验结果和分数；若提供旧的 claimChecks，跳过提取并只补评无效陈述。"""
    claims = []
    checks = []
    error = None
    stage = "提取陈述"
    try:
        if row.error or not row.answer or not row.answer.strip():
            raise InvalidJudgment("回答采集失败或内容为空，已跳过")
        sources = visible_messages(row.messages)
        if previous:
            claims = [Claim(claim=item["claim"], answer_quote=item["answerQuote"]) for item in previous]
            checks = previous
        else:
            claims = extract_claims(row.answer, extract, version=version)
        stage = "核验陈述"
        checks = verify_claims(claims, sources, verify, version=version, retry_invalid=True, previous=previous)
    except InvalidJudgment as exc:
        error = str(exc)
    except Exception as exc:
        # 不记录模型服务的原始异常，避免将请求内容或凭证写入报告。
        error = f"{stage}失败：{type(exc).__name__}"
    # 资料不足是一次有效判断，计入分母；裁判失败不是“没有依据”，不计入诊断分。
    valid = [item["supported"] for item in checks if "supported" in item]
    total = len(claims)
    if error:
        status = "FAILED"
    elif not total:
        status = "NO_CLAIMS"
    elif len(valid) < total:
        status = "PARTIAL" if valid else "FAILED"
        error = f"{total - len(valid)}/{total} 条陈述未通过核验，请查看 claimChecks"
    else:
        status = "COMPLETED"
    score = faithfulness(valid)
    return {
        "caseId": row.case_id, "group": row.group, "answer": row.answer,
        "status": status, "claimChecks": checks, "error": error,
        "validClaims": len(valid), "totalClaims": total,
        "reviewCoverage": len(valid) / total if total else None,
        "validClaimFaithfulness": score,
        "faithfulness": score if status == "COMPLETED" else None,
    }


def build_reviewers(version: str, *, model_name: str | None = None) -> tuple[Callable[[Messages], Extraction], Verifier]:
    """按指定版本和模型返回陈述提取、依据核验两个函数，确保两步使用同一裁判。"""
    model = get_llm_model(model=model_name)
    extract = model.with_structured_output(Extraction)
    # 编号模式先取得原始判断，再由本地按陈述编号独立校验。
    schema = verification_schema(version)
    verify = model.with_structured_output(schema.model_json_schema() if version in ID_VERSIONS else schema)
    return extract.invoke, verify.invoke


def main(argv: list[str] | None = None) -> None:
    """按命令行或传入参数读取回答，预览两步核验输入或另存忠实度报告。"""
    parser = argparse.ArgumentParser(description="提取回答中的事实并根据原始消息核验")
    parser.add_argument("path", nargs="?", type=Path, default=SAMPLE_ANSWERS)
    parser.add_argument("--version", choices=PROMPTS, default=DEFAULT_VERSION, help="裁判版本，默认 %(default)s")
    parser.add_argument("--model", default=config.llm_model, help="陈述提取和核验共用的裁判模型")
    parser.add_argument("--output", type=Path, help="另存核验结果，不覆盖已有报告")
    parser.add_argument("--preview", action="store_true", help="预览首份回答和可用证据，不调用模型")
    args = parser.parse_args(argv)
    output = args.output or faithfulness_path(args.path, args.version)
    if not args.preview and output.exists():
        parser.error(f"文件已存在，请用 --output 指定新文件：{output}")
    try:
        run = GenerationRun.model_validate_json(args.path.read_text(encoding="utf-8"))
        keys = {(row.case_id, row.group) for row in run.results}
        if not keys or len(keys) != len(run.results):
            parser.error("采集记录为空或同一题同一组出现重复回答")
        if args.preview:
            for row in run.results:
                if not row.error and row.answer and row.answer.strip():
                    prompts = PROMPTS[args.version]
                    print(f"第一步：提取陈述\n{prompts.extract}\n\n待评回答：{row.answer}")
                    print(f"\n第二步：核验依据（实际运行时再加入第一步的陈述）\n{prompts.verify}")
                    context, _ = prepare_evidence(visible_messages(row.messages), args.version)
                    print(json.dumps(context, ensure_ascii=False, indent=2))
                    return
            parser.error("没有可预览的有效回答")
        output.parent.mkdir(parents=True, exist_ok=True)
    except (OSError, ValueError) as exc:
        parser.error(f"无法准备忠实度评阅：{exc}")

    extract, verify = build_reviewers(args.version, model_name=args.model)
    results = []
    for index, row in enumerate(run.results, start=1):
        result = review_answer(row, extract, verify, version=args.version)
        results.append(result)
        score = result["validClaimFaithfulness"]
        label = result["error"] or "无可核实陈述"
        if score is not None:
            label = f"忠实度 {score:.1%}" if result["status"] == "COMPLETED" else f"仅有效陈述 {score:.1%}"
            label += f"，核验覆盖 {result['validClaims']}/{result['totalClaims']}"
        print(f"[{index}/{len(run.results)}] {row.case_id} / {row.group}：{result['status']}，{label}", flush=True)

    report = {
        "sourceFile": args.path.name, "split": run.split, "corpusVersion": run.corpus_version,
        "judgeProvider": config.llm_provider, "judgeModel": args.model,
        "judgePromptVersion": f"faithfulness-{args.version}", "results": results,
    }
    with output.open("x", encoding="utf-8") as file:
        json.dump(report, file, ensure_ascii=False, indent=2)
    partial = sum(row["status"] == "PARTIAL" for row in results)
    failures = sum(row["status"] == "FAILED" for row in results)
    print(f"共 {len(results)} 份，部分完成 {partial} 份，失败 {failures} 份，结果：{output}")
    if partial or failures:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
