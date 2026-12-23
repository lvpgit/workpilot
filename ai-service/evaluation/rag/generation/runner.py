"""读取已配对的生成输入，独立采集两组回答，不重新检索、不调用工具、不评分。"""

import argparse
from collections.abc import Callable
from pathlib import Path
from time import perf_counter
from typing import Literal

from langchain_core.messages import AIMessage

from app.agent.context_window import build_llm_context_window
from app.agent.llm_client import SYSTEM_PROMPT, build_user_prompt, get_llm_model
from app.config import config
from evaluation.rag.core.dataset import DatasetModel
from evaluation.rag.generation import SAMPLE_DIR
from evaluation.rag.generation.inputs import GenerationBatch, GenerationInput
from evaluation.rag.retrieval.runner import chunk_ids

Messages = list[dict[str, str]]
Group = Literal["reference", "retrieved"]


class GenerationRecord(DatasetModel):
    """保留一次调用实际发送的消息、回答和耗时，失败时用 error 区分调用异常与正常拒答。"""

    case_id: str
    group: Group
    chunk_ids: list[int]
    messages: Messages
    answer: str | None
    latency_ms: float
    error: str | None


class GenerationRun(DatasetModel):
    """保存整批回答及其来源，后续可按题号和组别独立评分，无需再次调用回答模型。"""

    split: str
    corpus_version: str
    input_file: str
    retrieval_file: str | None
    provider: str
    model: str
    prompt_version: str
    results: list[GenerationRecord]


def build_messages(item: GenerationInput) -> Messages:
    """用本组的历史、原问题和片段构造消息，返回按线上规则裁剪后的文本上下文。"""
    messages = [{"role": "system", "content": SYSTEM_PROMPT}]
    for turn in item.history:
        messages.append({"role": "user", "content": turn.user_message})
        messages.append({"role": "assistant", "content": turn.assistant_answer})
    messages.append({"role": "user", "content": build_user_prompt(item.question, item.contexts)})
    return build_llm_context_window(
        messages,
        max_messages=config.AGENT_CONTEXT_MAX_MESSAGES,
        recent_messages=config.AGENT_CONTEXT_RECENT_MESSAGES,
        max_chars=config.AGENT_CONTEXT_MAX_CHARS,
    )


def collect_answer(
    case_id: str, group: Group, item: GenerationInput, invoke: Callable[[Messages], AIMessage],
) -> GenerationRecord:
    """对一道题的一组输入调用一次模型，返回可复核的记录；题号和组别不传给模型。"""
    messages = build_messages(item)
    ids = chunk_ids(item.contexts)
    answer = error = None
    start = perf_counter()
    try:
        response = invoke(messages)
        if response.tool_calls:
            error = "模型请求调用工具，未执行"
        elif not response.text.strip():
            error = "模型返回空文本"
        else:
            answer = response.text.strip()
    except Exception as exc:
        # 第三方异常正文可能包含请求信息。只保存异常类型，继续采集其他题目。
        error = f"模型调用失败：{type(exc).__name__}"
    return GenerationRecord(
        case_id=case_id, group=group, chunk_ids=ids, messages=messages,
        answer=answer, error=error, latency_ms=round((perf_counter() - start) * 1000, 2),
    )


def collect_answers(batch: GenerationBatch, invoke: Callable[[Messages], AIMessage]) -> list[GenerationRecord]:
    """按题号依次采集标准组和实际检索组，返回两组各自的记录，不将上一组回答带入下一组。"""
    results = []
    for index, (case_id, pair) in enumerate(batch.pairs.items(), start=1):
        for group, item in (("reference", pair.reference), ("retrieved", pair.retrieved)):
            record = collect_answer(case_id, group, item, invoke)
            results.append(record)
            print(f"[{index}/{len(batch.pairs)}] {case_id} {group}：{record.error or '成功'}", flush=True)
    return results


def main(argv: list[str] | None = None) -> None:
    """按命令行或传入参数采集两组回答，另存结果，默认只处理三道样例。"""
    parser = argparse.ArgumentParser(description="按输入文件逐题调用回答模型，每题两次")
    parser.add_argument("path", type=Path, nargs="?", default=SAMPLE_DIR / "three-cases.json")
    parser.add_argument("--output", type=Path, help="输出 JSON 路径，默认在输入文件名后加 -answers")
    args = parser.parse_args(argv)
    output = args.output or args.path.with_name(f"{args.path.stem}-answers.json")
    if output.exists():
        parser.error(f"文件已存在，请用 --output 指定新文件：{output}")

    # 1. 只从输入快照读取数据，不加载题集中的标准答案，也不访问数据库。
    try:
        batch = GenerationBatch.model_validate_json(args.path.read_text(encoding="utf-8"))
        if not batch.pairs:
            parser.error("输入文件没有已配对的题目，请先检查 pending")
        output.parent.mkdir(parents=True, exist_ok=True)
    except (OSError, ValueError) as exc:
        parser.error(str(exc))

    # 2. 只使用基础聊天模型，避免工具调用引入两组输入之外的知识。
    print(f"模型：{config.llm_model}，已配对 {len(batch.pairs)} 题，跳过待复核 {len(batch.pending)} 题")
    results = collect_answers(batch, get_llm_model().invoke)
    run = GenerationRun(
        split=batch.split, corpus_version=batch.corpus_version, input_file=args.path.name,
        retrieval_file=batch.retrieval_file, provider=config.llm_provider, model=config.llm_model,
        prompt_version="workpilot-text-v1", results=results,
    )

    # 3. 失败记录也写入文件，不能静默跳过或拿默认答案代替。
    with output.open("x", encoding="utf-8") as file:
        file.write(run.model_dump_json(by_alias=True, indent=2))
    failures = sum(row.error is not None for row in results)
    print(f"成功 {len(results) - failures} 条，失败 {failures} 条，结果：{output}")
    if failures:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
