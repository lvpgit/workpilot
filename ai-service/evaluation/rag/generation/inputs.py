"""为同一道题准备标准片段和实际检索片段两组输入，不重新检索或调用模型。"""

import argparse
from pathlib import Path

from pydantic import model_validator

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import DatasetModel, QueryInput, RagDataset, load_dataset
from evaluation.rag.core.evidence_mapper import build_fact_groups, find_chunk_ids
from evaluation.rag.retrieval.runner import RetrievalRun


class GenerationInput(QueryInput):
    """只保留回答模型可见的问题、对话历史和按顺序排列的知识片段。"""

    contexts: list[KnowledgeContextItem]


class InputPair(DatasetModel):
    """将同一问题的两组输入放在一起，组名不进入模型消息。"""

    reference: GenerationInput
    retrieved: GenerationInput

    @model_validator(mode="after")
    def check_question(self) -> "InputPair":
        """加载已保存的输入时，确认两组比较的是同一问题和同一段历史。"""
        if self.reference.question != self.retrieved.question or self.reference.history != self.retrieved.history:
            raise ValueError("标准组和实际检索组的问题、对话历史必须一致")
        return self


class GenerationBatch(DatasetModel):
    """按题号保存可对照的输入和未能配对的原因，供预览和后续回答采集使用。"""

    split: str
    corpus_version: str
    retrieval_file: str | None = None
    pairs: dict[str, InputPair]
    pending: dict[str, str]


def build_generation_inputs(
    dataset: RagDataset,
    run: RetrievalRun,
    corpus: list[KnowledgeContextItem],
    case_ids: list[str] | None = None,
) -> GenerationBatch:
    """用题集、已保存的检索排名和同一份语料构建两组输入，默认处理所有可回答题。

    case_ids 可指定要预览的题号。版本或题目不一致时拒绝混用；单题缺少资料时
    记录在 pending 中，不用标准片段替换缺失的实际结果。
    """
    # 1. 先校验完整排名文件，再选题，避免把同一批次中未选的题误判为多余记录。
    records = run.records_by_case(dataset)
    cases = {case.id: case for case in dataset.cases if case.gold.expected_action == "answer"}
    if case_ids is not None:
        invalid = sorted(set(case_ids) - cases.keys())
        if invalid:
            raise ValueError(f"题号不存在或不是可回答题：{', '.join(invalid)}")
        cases = {key: cases[key] for key in case_ids}

    # 2. 两组都从同一份生效语料取正文。沿用检索评测的证据完整性检查。
    chunks = {item.chunk_id: item for item in corpus if item.chunk_id is not None}
    matches = {key: find_chunk_ids(evidence, corpus) for key, evidence in dataset.evidence.items()}
    _, missing = build_fact_groups(dataset, matches)
    pairs = {}
    pending = {}
    for key, case in cases.items():
        if key in missing:
            pending[key] = "未匹配到标注原文：" + ", ".join(missing[key])
            continue
        if key not in records:
            pending[key] = "缺少检索记录"
            continue
        ranking = records[key].final_ranking
        unknown = sorted(set(ranking) - chunks.keys())
        if unknown:
            pending[key] = f"生效语料中找不到检索片段：{unknown}"
            continue

        # 3. 标准组按要点选第一条备选证据的首个匹配片段，多个要点共用时只放一次。
        reference_ids = dict.fromkeys(matches[fact.any_of[0]][0] for fact in case.gold.required_facts)
        # 实际组原样保留最终排名（包括空结果）。两组都回答原问题，不使用改写后的检索词。
        query = case.input.model_dump()
        pairs[key] = InputPair(
            reference=GenerationInput(**query, contexts=[chunks[cid] for cid in reference_ids]),
            retrieved=GenerationInput(**query, contexts=[chunks[cid] for cid in ranking]),
        )
    return GenerationBatch(split=dataset.split, corpus_version=dataset.corpus_version, pairs=pairs, pending=pending)


def print_preview(batch: GenerationBatch) -> None:
    """打印每题的问题、历史和两组片段预览，并列出需要复核的题号及原因。"""
    for key, pair in batch.pairs.items():
        print(f"\n[{key}] {pair.reference.question}")
        for turn in pair.reference.history:
            print(f"  历史提问：{turn.user_message}\n  历史回复：{turn.assistant_answer}")
        for label, group in (("A 标准片段", pair.reference), ("B 实际检索", pair.retrieved)):
            print(f"  {label}：{len(group.contexts)} 条")
            for item in group.contexts:
                text = " ".join(item.content.split())
                preview = text[:100] + ("..." if len(text) > 100 else "")
                print(f"    #{item.chunk_id} {item.file_name or item.document_title}：{preview}")
    for key, reason in batch.pending.items():
        print(f"待复核 [{key}] {reason}")
    print(f"\n已配对 {len(batch.pairs)} 题，待复核 {len(batch.pending)} 题")


def main(argv: list[str] | None = None) -> None:
    """从命令行或传入参数读取题集、已有排名和 MySQL 语料，预览并按需保存两组输入。"""
    parser = argparse.ArgumentParser(description="对照标准片段和实际检索片段，不调用模型")
    parser.add_argument("path", type=Path, nargs="?", default=DATASETS_DIR / "dev-workpilot.json")
    parser.add_argument("--run", type=Path, help="已采集的检索排名 JSON")
    parser.add_argument("--cases", nargs="+", help="指定一个或多个可回答题的题号")
    parser.add_argument("--output", type=Path, help="另存完整输入 JSON，默认只打印预览")
    args = parser.parse_args(argv)
    path = args.run or OUTPUTS_DIR / f"{args.path.stem}-retrieval.json"
    if args.output and args.output.resolve() in (args.path.resolve(), path.resolve()):
        parser.error("输出路径不能覆盖题集或检索排名")
    if args.output and args.output.exists():
        parser.error(f"文件已存在，请用 --output 指定新文件：{args.output}")

    from evaluation.rag.core.corpus import load_corpus

    try:
        dataset = load_dataset(args.path)
        run = RetrievalRun.model_validate_json(path.read_text(encoding="utf-8"))
        batch = build_generation_inputs(dataset, run, load_corpus(), args.cases)
        batch.retrieval_file = path.name
        print_preview(batch)
        if args.output:
            # 回答和评阅按这份输入复核，重做实验时必须保留原批次。
            args.output.parent.mkdir(parents=True, exist_ok=True)
            with args.output.open("x", encoding="utf-8") as file:
                file.write(batch.model_dump_json(by_alias=True, exclude_none=True, indent=2))
            print(f"完整输入：{args.output}")
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
