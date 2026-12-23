"""按题集采集真实检索排名，保存为可重复评分的 JSON，不加载标准片段或计算指标。"""

from __future__ import annotations

import argparse
from collections.abc import Callable
from pathlib import Path
from time import perf_counter
from typing import TYPE_CHECKING

from app.schemas import KnowledgeContextItem
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import DEFAULT_DATASET, DatasetModel, RagDataset, load_dataset

if TYPE_CHECKING:
    from app.rag.retrieval import RagRetrievalResult


class RetrievalRecord(DatasetModel):
    """保留原题、三阶段排名和检索耗时；改写实验另记实际检索词与改写耗时。"""

    case_id: str
    case_type: str
    query: str
    # query 始终与题集原文对齐。未启用改写时，原文就是实际检索词。
    retrieval_query: str | None = None
    rewrite_ms: float | None = None
    raw_ranking: list[int]
    filtered_ranking: list[int]
    final_ranking: list[int]
    rerank_fallback: bool
    latency_ms: float


class RetrievalRun(DatasetModel):
    """将一次采集的题集标识、关键检索配置和逐题结果保存在一起，供离线评测读取。"""

    split: str
    corpus_version: str
    collection: str
    top_k: int
    hybrid_enabled: bool
    # 旧采集文件只有 hybridEnabled，关闭混合检索时默认走稠密向量。
    sparse_only: bool = False
    rerank_provider: str | None
    rerank_top_n: int | None
    results: list[RetrievalRecord]

    def records_by_case(self, dataset: RagDataset) -> dict[str, RetrievalRecord]:
        """核对题集版本、题号和原始问题，返回按题号索引的检索记录。

        缺少记录的题由调用方处理：检索评分计零分，生成评测则需复核。
        """
        if (self.split, self.corpus_version) != (dataset.split, dataset.corpus_version):
            raise ValueError("采集文件的 split 或 corpusVersion 与评测集不一致")

        cases = {case.id: case for case in dataset.cases}
        records = {}
        for row in self.results:
            if row.case_id in records:
                raise ValueError(f"采集文件中题号重复：{row.case_id}")
            case = cases.get(row.case_id)
            if not case or row.query != case.input.question or row.case_type != case.case_type:
                raise ValueError(f"采集记录与评测集的题号、问题或题型不一致：{row.case_id}")
            records[row.case_id] = row
        return records


def chunk_ids(items: list[KnowledgeContextItem]) -> list[int]:
    """按检索器返回顺序提取片段 ID，重复项交给评分阶段按统一规则处理。"""
    ids = []
    for item in items:
        if item.chunk_id is None:
            # 静默跳过会让后续片段的名次提前，导致 MRR 和 nDCG 虚高。
            raise ValueError("检索片段缺少 chunkId，无法记录完整排名")
        ids.append(item.chunk_id)
    return ids


def collect_rankings(
    dataset: RagDataset, retriever: Callable[[str], RagRetrievalResult]
) -> list[RetrievalRecord]:
    """按题集顺序将需要查库的原问题交给检索函数，返回逐题排名，不执行路由或改写。"""
    records = []
    for case in dataset.cases:
        if not case.gold.should_retrieve:
            continue

        # 检索器只能收到本轮问题。一次调用同时取得三份排名，避免重复请求模型。
        query = case.input.question
        try:
            start = perf_counter()
            result = retriever(query)
            latency_ms = (perf_counter() - start) * 1000
            record = RetrievalRecord(
                case_id=case.id,
                case_type=case.case_type,
                query=query,
                raw_ranking=chunk_ids(result.raw_results),
                filtered_ranking=chunk_ids(result.filtered_results),
                final_ranking=chunk_ids(result.final_results),
                rerank_fallback=result.rerank_fallback,
                latency_ms=round(latency_ms, 2),
            )
        except Exception as error:
            # 正常空结果可以评分，执行失败则中止，不能用空排名冒充未命中。
            raise RuntimeError(f"题目 {case.id} 采集失败：{error}") from error
        records.append(record)
    return records


def main() -> None:
    """从命令行读取题集和可选输出路径，调用正式检索链路并保存本次排名。"""
    parser = argparse.ArgumentParser(description="采集知识库检索排名，不执行答案生成或评分")
    parser.add_argument("path", nargs="?", type=Path, default=DEFAULT_DATASET, help="评测集 JSON")
    parser.add_argument("--output", type=Path, help="结果 JSON 路径，默认保存在 evaluation/rag/outputs")
    args = parser.parse_args()
    output = args.output or OUTPUTS_DIR / f"{args.path.stem}-retrieval.json"
    if output.resolve() == args.path.resolve():
        parser.error("输出路径不能覆盖输入题集")
    dataset = load_dataset(args.path)

    # 延迟加载正式检索依赖，查看帮助和离线读取排名时不需要模型环境。
    from app.config import config
    from app.rag.retrieval import retrieve_knowledge_details

    run = RetrievalRun(
        split=dataset.split,
        corpus_version=dataset.corpus_version,
        collection=config.qdrant_collection,
        top_k=config.rag_top_k,
        hybrid_enabled=config.rag_hybrid_enabled,
        rerank_provider=config.rag_rerank_provider if config.rag_rerank_enabled else None,
        rerank_top_n=config.rag_rerank_top_n if config.rag_rerank_enabled else None,
        results=collect_rankings(dataset, retrieve_knowledge_details),
    )
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(run.model_dump_json(by_alias=True, indent=2), encoding="utf-8")
    for row in run.results:
        status = "（重排回退）" if row.rerank_fallback else ""
        print(f"{row.case_id}：原始 {row.raw_ranking}，过滤 {row.filtered_ranking}，"
              f"最终 {row.final_ranking}{status}，耗时 {row.latency_ms} ms")
    print(f"已采集 {len(run.results)} 题，结果保存至 {output}")


if __name__ == "__main__":
    main()
