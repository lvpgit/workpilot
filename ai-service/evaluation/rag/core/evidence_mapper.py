"""用完整语料定位人工标注的原文，生成问题与相关片段的对应关系（Qrels）。"""

import argparse
import json
from pathlib import Path

from app.schemas import KnowledgeContextItem
from evaluation.rag.core.dataset import DEFAULT_DATASET, Evidence, RagDataset, load_dataset

# 外层键为题号，内层键为片段 ID。只标已知正例，未出现的片段不代表人工判定无关。
Qrels = dict[str, dict[str, int]]
FactGroups = dict[str, list[set[str]]]


def normalize(text: str) -> str:
    """去掉原文中的排版空白，保留数字、标点和其他字符用于精确匹配。"""
    return "".join(text.split())


def find_chunk_ids(evidence: Evidence, corpus: list[KnowledgeContextItem]) -> list[int]:
    """在指定文档和章节中找出包含完整引文的片段，返回所有匹配的 Chunk ID。"""
    quote = normalize(evidence.quote)
    section = normalize(evidence.section)
    matches = []
    for chunk in corpus:
        if evidence.document not in (chunk.file_name, chunk.document_title):
            continue
        if section not in (normalize(chunk.section_title or ""), normalize(chunk.heading_path or "")):
            continue
        # 切片重叠可能让多个片段包含同一条完整证据，不能在第一次命中时停止。
        if chunk.chunk_id is not None and quote in normalize(chunk.content):
            matches.append(chunk.chunk_id)
    return matches


def build_fact_groups(
    dataset: RagDataset, evidence_chunks: dict[str, list[int]]
) -> tuple[FactGroups, dict[str, list[str]]]:
    """按题目保留每个必答要点的候选片段，返回分组和待复核的缺失证据。

    [{"172", "179"}] 表示一个要点，任一片段即可支持；
    [{"172"}, {"175"}] 表示两个要点，需要分别命中才算覆盖完整。
    """
    groups = {}
    pending = {}
    for case in dataset.cases:
        if case.gold.expected_action != "answer":
            continue

        facts = case.gold.required_facts
        evidence_ids = {key for point in facts for key in point.any_of}
        missing = sorted(key for key in evidence_ids if not evidence_chunks.get(key))
        if missing:
            # 即使另一个来源足以回答，也不能默默缩小标准正例集合，导致 Recall 虚高。
            pending[case.id] = missing
            continue

        # 组内合并可替代来源，组间不去重：同一片段可能同时支持多个要点。
        groups[case.id] = [
            {str(cid) for key in point.any_of for cid in evidence_chunks[key]}
            for point in facts
        ]
    return groups, pending


def qrels_from_groups(groups: FactGroups) -> Qrels:
    """将每题各要点的候选片段合并去重，返回供片段级指标使用的相关性标注。"""
    qrels = {}
    for case_id, fact_groups in groups.items():
        # 排序只为稳定输出，不代表检索排名。
        chunk_ids = set().union(*fact_groups)
        qrels[case_id] = {cid: 1 for cid in sorted(chunk_ids, key=int)}
    return qrels


def build_qrels(
    dataset: RagDataset, evidence_chunks: dict[str, list[int]]
) -> tuple[Qrels, dict[str, list[str]]]:
    """为每道可回答的题目汇总已标注的相关片段，供后续与实际检索结果对比。

    参数：
        dataset：评测集，每道题通过 requiredFacts 中的 anyOf 引用证据 ID。
        evidence_chunks：每条证据在当前语料中匹配到的全部 Chunk ID。

    返回 (qrels, pending)：
        qrels：{题目 ID: {片段 ID: 1}}。1 表示相关，不是相似度或排名。
        pending：{题目 ID: [未匹配的证据 ID]}。这些题暂不进入 qrels，测试题构造存在问题，数据库中不存在该证据（相关片段对应的文档）。
        非 answer 题不参与片段相关性评测，两个结果中都不包含它们。

    以 refund-promise（case ID） 为例，假设两条可替代证据的映射为
    {"channel-rule（evidence ID）": [172] （chunk ID）, "delay-rule": [179]}，则该题的标准正例为
    qrels["refund-promise"] = {"172": 1, "179": 1}。
    两个片段都相关，但命中任意一个就能回答。若 delay-rule 没有匹配到片段，
    则只记录 pending["refund-promise"] = ["delay-rule"]，等待复核。(构造出的该题的标准答案在数据库中不存在)
    """
    groups, pending = build_fact_groups(dataset, evidence_chunks)
    return qrels_from_groups(groups), pending


def main() -> None:
    """读取指定评测集与本机生效语料，打印证据映射、待复核项和可用的 Qrels。"""
    # 离线示例只需要映射逻辑，不加载数据库配置。
    from evaluation.rag.core.corpus import load_corpus

    parser = argparse.ArgumentParser(description="检查证据与当前知识库的对应关系，不调用模型")
    parser.add_argument("path", nargs="?", type=Path, default=DEFAULT_DATASET)
    dataset = load_dataset(parser.parse_args().path)

    # 1. 从完整语料定位证据，不用检索器返回的 Top-K 反推标准答案。
    corpus = load_corpus()
    print(f"评测集：{dataset.split} / {dataset.corpus_version}，当前生效片段：{len(corpus)}")
    evidence_chunks = {}
    for key, evidence in dataset.evidence.items():
        ids = find_chunk_ids(evidence, corpus)
        evidence_chunks[key] = ids
        print(f"  {key} -> {ids}" if ids else f"  {key} 未匹配：{evidence.document} / {evidence.section}")

    # 2. 将证据映射转为题目级正例，区分缺失标注与不适用的题目。
    qrels, pending = build_qrels(dataset, evidence_chunks)
    for case_id, missing in pending.items():
        print(f"待复核 {case_id}：{', '.join(missing)}")
    for case in dataset.cases:
        if case.gold.expected_action != "answer":
            print(f"不计入检索正例 {case.id}：{case.gold.expected_action}")
    print("Qrels：", json.dumps(qrels, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
