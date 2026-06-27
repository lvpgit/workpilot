import argparse
import json
import random
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from build_reranker_dataset import (
    build_passage,
    hit_key,
    is_hard_negative,
    load_results,
    sample_negatives,
    should_build_case,
    split_hits_by_label,
    write_jsonl,
)


DEFAULT_RESULTS_PATH = Path("evaluation/rag_results_reranker.json")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/data")
DEFAULT_RANDOM_SEED = 42


@dataclass(frozen=True)
class EmbeddingDatasetBuildConfig:
    """功能描述：保存 embedding 微调数据构造脚本的运行配置。"""

    results_path: Path
    output_dir: Path
    eval_ratio: float
    random_seed: int
    max_negatives_per_positive: int


def parse_args() -> EmbeddingDatasetBuildConfig:
    """
    功能描述：解析命令行参数并生成 embedding 数据构造配置。
    参数描述：无。
    返回值描述：返回包含输入文件、输出目录、评估集比例和负样本采样上限的配置对象。
    """
    parser = argparse.ArgumentParser(
        description="Build embedding fine-tuning data from RAG evaluation results.",
    )
    parser.add_argument(
        "--results",
        type=Path,
        default=DEFAULT_RESULTS_PATH,
        help="Path to rag_results_reranker.json.",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Directory for generated jsonl files.",
    )
    parser.add_argument(
        "--eval-ratio",
        type=float,
        default=0.3,
        help="Ratio of caseIds assigned to eval split.",
    )
    parser.add_argument(
        "--random-seed",
        type=int,
        default=DEFAULT_RANDOM_SEED,
        help="Random seed for deterministic split and sampling.",
    )
    parser.add_argument(
        "--max-negatives-per-positive",
        type=int,
        default=3,
        help="Maximum negative passages sampled for each positive passage.",
    )
    args = parser.parse_args()
    if not 0 < args.eval_ratio < 1:
        raise ValueError("--eval-ratio 必须在 0 到 1 之间")
    if args.max_negatives_per_positive <= 0:
        raise ValueError("--max-negatives-per-positive 必须大于 0")
    return EmbeddingDatasetBuildConfig(
        results_path=args.results,
        output_dir=args.output_dir,
        eval_ratio=args.eval_ratio,
        random_seed=args.random_seed,
        max_negatives_per_positive=args.max_negatives_per_positive,
    )


def build_embedding_datasets(
    results: dict[str, Any],
    *,
    max_negatives_per_positive: int,
    random_seed: int,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """
    功能描述：从 RAG 评估结果中构造 embedding 微调的 pair 和 triplet 样本。
    参数描述：results 为评估结果，max_negatives_per_positive 为每个正样本最多采样的负样本数，random_seed 为随机种子。
    返回值描述：返回 pair_records 和 triplet_records 两个样本列表。
    """
    rng = random.Random(random_seed)
    pair_records: list[dict[str, Any]] = []
    triplet_records: list[dict[str, Any]] = []
    pair_keys: set[tuple[str, str]] = set()

    for case in results.get("results", []):
        if not should_build_case(case):
            continue
        positives, negatives = split_hits_by_label(case)
        if not positives:
            continue
        for positive in positives:
            pair_record = build_pair_record(case, positive)
            pair_key = (
                str(pair_record["caseId"]),
                str(pair_record["positiveChunkId"]),
            )
            if pair_key not in pair_keys:
                pair_records.append(pair_record)
                pair_keys.add(pair_key)

            if not negatives:
                continue
            sampled_negatives = sample_negatives(
                positives,
                negatives,
                max_negatives_per_positive=max_negatives_per_positive,
                rng=rng,
            )
            for negative in sampled_negatives:
                triplet_records.append(build_triplet_record(case, positive, negative))

    return pair_records, triplet_records


def build_pair_record(case: dict[str, Any], positive: dict[str, Any]) -> dict[str, Any]:
    """
    功能描述：将一个 query 和 positive 片段组合为 embedding pair 训练记录。
    参数描述：case 为评估用例，positive 为正样本文档片段。
    返回值描述：返回适合 MultipleNegativesRankingLoss 等训练方式使用的 pair 样本。
    """
    query = case.get("retrievalQuery") or case.get("query") or ""
    return {
        "caseId": case.get("id"),
        "caseType": case.get("caseType"),
        "query": query,
        "originalQuery": case.get("query"),
        "positive": build_passage(positive),
        "positiveChunkId": positive.get("chunkId"),
        "positiveFileName": positive.get("fileName"),
        "positiveDocumentTitle": positive.get("documentTitle"),
        "positiveHeadingPath": positive.get("headingPath"),
        "source": "rag_evaluation",
    }


def build_triplet_record(
    case: dict[str, Any],
    positive: dict[str, Any],
    negative: dict[str, Any],
) -> dict[str, Any]:
    """
    功能描述：将一个 query、positive 和 negative 片段组合为 embedding triplet 训练记录。
    参数描述：case 为评估用例，positive 为正样本片段，negative 为负样本片段。
    返回值描述：返回适合 Triplet Loss 或 hard negative 训练方式使用的 triplet 样本。
    """
    query = case.get("retrievalQuery") or case.get("query") or ""
    return {
        "caseId": case.get("id"),
        "caseType": case.get("caseType"),
        "query": query,
        "originalQuery": case.get("query"),
        "positive": build_passage(positive),
        "negative": build_passage(negative),
        "positiveChunkId": positive.get("chunkId"),
        "negativeChunkId": negative.get("chunkId"),
        "positiveFileName": positive.get("fileName"),
        "negativeFileName": negative.get("fileName"),
        "positiveDocumentTitle": positive.get("documentTitle"),
        "negativeDocumentTitle": negative.get("documentTitle"),
        "positiveHeadingPath": positive.get("headingPath"),
        "negativeHeadingPath": negative.get("headingPath"),
        "negativeType": "hard" if is_hard_negative([positive], negative) else "easy",
        "source": "rag_evaluation",
    }


def write_summary(
    path: Path,
    *,
    train_pairs: list[dict[str, Any]],
    eval_pairs: list[dict[str, Any]],
    train_triplets: list[dict[str, Any]],
    eval_triplets: list[dict[str, Any]],
    all_pairs: list[dict[str, Any]],
    all_triplets: list[dict[str, Any]],
    config: EmbeddingDatasetBuildConfig,
) -> None:
    """
    功能描述：写入 embedding 微调数据集构造摘要。
    参数描述：path 为摘要文件路径，各 records 参数为不同切分后的样本集合，config 为构造配置。
    返回值描述：无。
    """
    summary = {
        "source": str(config.results_path),
        "pairFiles": {
            "train": "embedding_train_pairs.jsonl",
            "eval": "embedding_eval_pairs.jsonl",
        },
        "tripletFiles": {
            "train": "embedding_train_triplets.jsonl",
            "eval": "embedding_eval_triplets.jsonl",
        },
        "trainPairs": len(train_pairs),
        "evalPairs": len(eval_pairs),
        "totalPairs": len(all_pairs),
        "trainTriplets": len(train_triplets),
        "evalTriplets": len(eval_triplets),
        "totalTriplets": len(all_triplets),
        "trainPairCases": sorted({record["caseId"] for record in train_pairs}),
        "evalPairCases": sorted({record["caseId"] for record in eval_pairs}),
        "trainTripletCases": sorted({record["caseId"] for record in train_triplets}),
        "evalTripletCases": sorted({record["caseId"] for record in eval_triplets}),
        "hardNegativeTriplets": sum(
            1 for record in all_triplets if record["negativeType"] == "hard"
        ),
        "easyNegativeTriplets": sum(
            1 for record in all_triplets if record["negativeType"] == "easy"
        ),
        "evalRatio": config.eval_ratio,
        "randomSeed": config.random_seed,
        "maxNegativesPerPositive": config.max_negatives_per_positive,
    }
    path.write_text(
        json.dumps(summary, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def split_records_by_shared_case(
    pair_records: list[dict[str, Any]],
    triplet_records: list[dict[str, Any]],
    *,
    eval_ratio: float,
    random_seed: int,
) -> tuple[
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
    list[dict[str, Any]],
]:
    """
    功能描述：使用同一组 caseId 同时切分 pair 和 triplet 数据，避免两类数据的验证集不一致。
    参数描述：pair_records 为 pair 样本，triplet_records 为 triplet 样本，eval_ratio 为验证集比例，random_seed 为随机种子。
    返回值描述：依次返回 train_pairs、eval_pairs、train_triplets、eval_triplets。
    """
    case_ids = sorted({
        record["caseId"]
        for record in [*pair_records, *triplet_records]
    })
    rng = random.Random(random_seed)
    rng.shuffle(case_ids)
    eval_count = max(1, round(len(case_ids) * eval_ratio))
    eval_case_ids = set(case_ids[:eval_count])

    train_pairs = [
        record for record in pair_records if record["caseId"] not in eval_case_ids
    ]
    eval_pairs = [
        record for record in pair_records if record["caseId"] in eval_case_ids
    ]
    train_triplets = [
        record for record in triplet_records if record["caseId"] not in eval_case_ids
    ]
    eval_triplets = [
        record for record in triplet_records if record["caseId"] in eval_case_ids
    ]
    return train_pairs, eval_pairs, train_triplets, eval_triplets


def validate_records(
    pair_records: list[dict[str, Any]],
    triplet_records: list[dict[str, Any]],
) -> None:
    """
    功能描述：校验生成的 embedding 数据是否满足后续训练的最低要求。
    参数描述：pair_records 为 pair 样本列表，triplet_records 为 triplet 样本列表。
    返回值描述：无；若样本为空或出现正负样本相同则抛出异常。
    """
    if not pair_records:
        raise ValueError("未生成任何 embedding pair 样本")
    if not triplet_records:
        raise ValueError("未生成任何 embedding triplet 样本")
    invalid_triplets = [
        record
        for record in triplet_records
        if record.get("positiveChunkId") == record.get("negativeChunkId")
        or hit_key({"chunkId": record.get("positiveChunkId")})
        == hit_key({"chunkId": record.get("negativeChunkId")})
    ]
    if invalid_triplets:
        raise ValueError(f"存在正负样本相同的 triplet，数量={len(invalid_triplets)}")


def main() -> None:
    """
    功能描述：执行 embedding 微调数据构造流程。
    参数描述：无。
    返回值描述：无。
    """
    config = parse_args()
    results = load_results(config.results_path)
    pair_records, triplet_records = build_embedding_datasets(
        results,
        max_negatives_per_positive=config.max_negatives_per_positive,
        random_seed=config.random_seed,
    )
    validate_records(pair_records, triplet_records)

    train_pairs, eval_pairs, train_triplets, eval_triplets = split_records_by_shared_case(
        pair_records,
        triplet_records,
        eval_ratio=config.eval_ratio,
        random_seed=config.random_seed,
    )

    write_jsonl(config.output_dir / "embedding_train_pairs.jsonl", train_pairs)
    write_jsonl(config.output_dir / "embedding_eval_pairs.jsonl", eval_pairs)
    write_jsonl(config.output_dir / "embedding_train_triplets.jsonl", train_triplets)
    write_jsonl(config.output_dir / "embedding_eval_triplets.jsonl", eval_triplets)
    write_summary(
        config.output_dir / "embedding_dataset_summary.json",
        train_pairs=train_pairs,
        eval_pairs=eval_pairs,
        train_triplets=train_triplets,
        eval_triplets=eval_triplets,
        all_pairs=pair_records,
        all_triplets=triplet_records,
        config=config,
    )
    print(
        "Embedding dataset built: "
        f"pairs train={len(train_pairs)}, eval={len(eval_pairs)}, total={len(pair_records)}; "
        f"triplets train={len(train_triplets)}, eval={len(eval_triplets)}, total={len(triplet_records)}"
    )


if __name__ == "__main__":
    main()
