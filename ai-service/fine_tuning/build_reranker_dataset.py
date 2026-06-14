import argparse
import json
import random
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any


DEFAULT_RESULTS_PATH = Path("evaluation/rag_results_reranker.json")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/data")
DEFAULT_RANDOM_SEED = 42


@dataclass(frozen=True)
class DatasetBuildConfig:
    """功能描述：保存 reranker 微调数据构造脚本的运行配置。"""

    results_path: Path
    output_dir: Path
    eval_ratio: float
    random_seed: int
    max_negatives_per_positive: int


def parse_args() -> DatasetBuildConfig:
    """
    功能描述：解析命令行参数并生成数据构造配置。
    参数描述：无。
    返回值描述：返回包含输入文件、输出目录、切分比例和采样上限的配置对象。
    """
    parser = argparse.ArgumentParser(
        description="Build pairwise reranker fine-tuning data from RAG evaluation results.",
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
    return DatasetBuildConfig(
        results_path=args.results,
        output_dir=args.output_dir,
        eval_ratio=args.eval_ratio,
        random_seed=args.random_seed,
        max_negatives_per_positive=args.max_negatives_per_positive,
    )


def load_results(results_path: Path) -> dict[str, Any]:
    """
    功能描述：读取 RAG 离线评估结果文件。
    参数描述：results_path 为 rag_results_reranker.json 文件路径。
    返回值描述：返回解析后的评估结果字典。
    """
    if not results_path.exists():
        raise FileNotFoundError(f"评估结果文件不存在：{results_path}")
    return json.loads(results_path.read_text(encoding="utf-8"))


def build_dataset(
    results: dict[str, Any],
    *,
    max_negatives_per_positive: int,
    random_seed: int,
) -> list[dict[str, Any]]:
    """
    功能描述：从 RAG 评估结果中构造 pairwise reranker 微调样本。
    参数描述：results 为评估结果，max_negatives_per_positive 为每个 positive 最大负样本数，random_seed 为采样种子。
    返回值描述：返回 pairwise jsonl 记录列表。
    """
    rng = random.Random(random_seed)
    records: list[dict[str, Any]] = []
    for case in results.get("results", []):
        if not should_build_case(case):
            continue
        positives, negatives = split_hits_by_label(case)
        if not positives or not negatives:
            continue
        for positive in positives:
            sampled_negatives = sample_negatives(
                positives,
                negatives,
                max_negatives_per_positive=max_negatives_per_positive,
                rng=rng,
            )
            for negative in sampled_negatives:
                records.append(build_pairwise_record(case, positive, negative))
    return records


def should_build_case(case: dict[str, Any]) -> bool:
    """
    功能描述：判断某条评估 case 是否适合构造 reranker 微调样本。
    参数描述：case 为单条 RAG 评估结果。
    返回值描述：返回是否应从该 case 构造样本。
    """
    return bool(
        case.get("expected_should_retrieve")
        and case.get("expected_documents")
        and case.get("rawHits")
    )


def split_hits_by_label(case: dict[str, Any]) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """
    功能描述：按 expected document、heading 和 keyword 将 rawHits 划分为正样本和负样本。
    参数描述：case 为单条 RAG 评估结果。
    返回值描述：返回 positives 和 negatives 两个候选列表。
    """
    raw_hits = case.get("rawHits") or []
    strict_positives = [hit for hit in raw_hits if is_positive_hit(case, hit, strict=True)]
    fallback_positives = [
        hit for hit in raw_hits if is_positive_hit(case, hit, strict=False)
    ]
    positives = strict_positives or fallback_positives[:1]
    positive_keys = {hit_key(hit) for hit in positives}
    negatives = [
        hit
        for hit in raw_hits
        if hit_key(hit) not in positive_keys
    ]
    return positives, negatives


def is_positive_hit(case: dict[str, Any], hit: dict[str, Any], *, strict: bool) -> bool:
    """
    功能描述：判断候选片段是否可作为当前问题的正样本。
    参数描述：case 为评估用例，hit 为候选片段，strict 表示是否要求章节或关键词同时命中。
    返回值描述：返回该候选是否为 positive。
    """
    if not matches_expected_document(case, hit):
        return False
    if not strict:
        return True
    return (
        matches_expected_heading(case, hit)
        or count_keyword_matches(case, hit) >= min_required_keyword_matches(case)
    )


def min_required_keyword_matches(case: dict[str, Any]) -> int:
    """
    功能描述：计算 strict positive 至少需要命中的关键词数量，降低单个泛化词导致的误标注。
    参数描述：case 为评估用例。
    返回值描述：返回当前 case 的最小关键词命中数。
    """
    keywords = [
        keyword
        for keyword in case.get("expectedKeywords", [])
        if normalize_text(keyword)
    ]
    if not keywords:
        return 1
    return min(2, len(keywords))


def matches_expected_document(case: dict[str, Any], hit: dict[str, Any]) -> bool:
    """
    功能描述：判断候选片段文件名是否命中期望文档。
    参数描述：case 为评估用例，hit 为候选片段。
    返回值描述：返回是否命中 expected_documents。
    """
    expected_documents = {
        normalize_text(document)
        for document in case.get("expected_documents", [])
    }
    return normalize_text(hit.get("fileName") or "") in expected_documents


def matches_expected_heading(case: dict[str, Any], hit: dict[str, Any]) -> bool:
    """
    功能描述：判断候选片段标题或路径是否命中期望章节。
    参数描述：case 为评估用例，hit 为候选片段。
    返回值描述：返回是否命中 expectedHeadingPaths 或 expectedHeadingTerms。
    """
    heading_text = normalize_text(" ".join([
        hit.get("headingPath") or "",
        hit.get("sectionTitle") or "",
    ]))
    expected_paths = [
        normalize_text(path)
        for path in case.get("expectedHeadingPaths", [])
    ]
    expected_terms = [
        normalize_text(term)
        for term in case.get("expectedHeadingTerms", [])
    ]
    return any(path and path in heading_text for path in expected_paths) or any(
        term and term in heading_text for term in expected_terms
    )


def count_keyword_matches(case: dict[str, Any], hit: dict[str, Any]) -> int:
    """
    功能描述：统计候选片段正文命中的期望关键词数量。
    参数描述：case 为评估用例，hit 为候选片段。
    返回值描述：返回关键词命中数量。
    """
    passage_text = normalize_text(build_passage(hit))
    return sum(
        1
        for keyword in case.get("expectedKeywords", [])
        if normalize_text(keyword) in passage_text
    )


def sample_negatives(
    positives: list[dict[str, Any]],
    negatives: list[dict[str, Any]],
    *,
    max_negatives_per_positive: int,
    rng: random.Random,
) -> list[dict[str, Any]]:
    """
    功能描述：为一个 positive 采样负样本，并优先保留 hard negative。
    参数描述：positives 为正样本列表，negatives 为候选负样本列表，max_negatives_per_positive 为采样上限，rng 为随机数生成器。
    返回值描述：返回采样后的负样本列表。
    """
    hard_negatives = [hit for hit in negatives if is_hard_negative(positives, hit)]
    easy_negatives = [hit for hit in negatives if hit_key(hit) not in {hit_key(item) for item in hard_negatives}]
    selected = hard_negatives[:max_negatives_per_positive]
    remaining_slots = max_negatives_per_positive - len(selected)
    if remaining_slots > 0:
        rng.shuffle(easy_negatives)
        selected.extend(easy_negatives[:remaining_slots])
    return selected


def is_hard_negative(positives: list[dict[str, Any]], hit: dict[str, Any]) -> bool:
    """
    功能描述：判断负样本是否属于主题接近但不能直接回答的 hard negative。
    参数描述：positives 为当前问题正样本，hit 为候选负样本。
    返回值描述：返回是否为 hard negative。
    """
    positive_documents = {item.get("fileName") for item in positives}
    if hit.get("fileName") in positive_documents:
        return True
    positive_titles = {
        normalize_text(item.get("documentTitle") or "")
        for item in positives
    }
    hit_title = normalize_text(hit.get("documentTitle") or "")
    return bool(hit_title and hit_title in positive_titles)


def build_pairwise_record(
    case: dict[str, Any],
    positive: dict[str, Any],
    negative: dict[str, Any],
) -> dict[str, Any]:
    """
    功能描述：将一个 query、positive 和 negative 组合为 pairwise 训练记录。
    参数描述：case 为评估用例，positive 为正样本片段，negative 为负样本片段。
    返回值描述：返回可写入 jsonl 的训练样本字典。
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
        "negativeType": "hard" if is_hard_negative([positive], negative) else "easy",
    }


def build_passage(hit: dict[str, Any]) -> str:
    """
    功能描述：将候选片段的元数据和正文拼接为 reranker 训练 passage。
    参数描述：hit 为候选片段。
    返回值描述：返回包含文档标题、章节路径、片段标题和预览正文的文本。
    """
    parts = [
        f"文档标题：{hit.get('documentTitle')}" if hit.get("documentTitle") else "",
        f"文件名：{hit.get('fileName')}" if hit.get("fileName") else "",
        f"章节路径：{hit.get('headingPath')}" if hit.get("headingPath") else "",
        f"片段标题：{hit.get('sectionTitle')}" if hit.get("sectionTitle") else "",
        f"片段内容：{hit.get('preview') or hit.get('content') or ''}",
    ]
    return "\n".join(part for part in parts if part)


def split_records_by_case(
    records: list[dict[str, Any]],
    *,
    eval_ratio: float,
    random_seed: int,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """
    功能描述：按 caseId 切分训练集和评估集，避免同一 case 泄漏到两个集合。
    参数描述：records 为样本列表，eval_ratio 为评估集比例，random_seed 为随机种子。
    返回值描述：返回 train_records 和 eval_records。
    """
    case_ids = sorted({record["caseId"] for record in records})
    rng = random.Random(random_seed)
    rng.shuffle(case_ids)
    eval_count = max(1, round(len(case_ids) * eval_ratio))
    eval_case_ids = set(case_ids[:eval_count])
    train_records = [
        record
        for record in records
        if record["caseId"] not in eval_case_ids
    ]
    eval_records = [
        record
        for record in records
        if record["caseId"] in eval_case_ids
    ]
    return train_records, eval_records


def write_jsonl(path: Path, records: list[dict[str, Any]]) -> None:
    """
    功能描述：将样本列表写入 jsonl 文件。
    参数描述：path 为输出文件路径，records 为样本列表。
    返回值描述：无。
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as file:
        for record in records:
            file.write(json.dumps(record, ensure_ascii=False) + "\n")


def write_summary(
    path: Path,
    *,
    train_records: list[dict[str, Any]],
    eval_records: list[dict[str, Any]],
    all_records: list[dict[str, Any]],
    config: DatasetBuildConfig,
) -> None:
    """
    功能描述：写入 reranker 微调数据集构造摘要。
    参数描述：path 为摘要路径，train_records/eval_records/all_records 为样本集合，config 为构造配置。
    返回值描述：无。
    """
    summary = {
        "source": str(config.results_path),
        "trainRecords": len(train_records),
        "evalRecords": len(eval_records),
        "totalRecords": len(all_records),
        "trainCases": sorted({record["caseId"] for record in train_records}),
        "evalCases": sorted({record["caseId"] for record in eval_records}),
        "hardNegativeRecords": sum(
            1 for record in all_records if record["negativeType"] == "hard"
        ),
        "easyNegativeRecords": sum(
            1 for record in all_records if record["negativeType"] == "easy"
        ),
        "evalRatio": config.eval_ratio,
        "randomSeed": config.random_seed,
        "maxNegativesPerPositive": config.max_negatives_per_positive,
    }
    path.write_text(
        json.dumps(summary, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def hit_key(hit: dict[str, Any]) -> str:
    """
    功能描述：为候选片段生成稳定去重键。
    参数描述：hit 为候选片段。
    返回值描述：返回 chunkId 优先的字符串键。
    """
    if hit.get("chunkId") is not None:
        return f"chunk:{hit['chunkId']}"
    return "|".join([
        hit.get("fileName") or "",
        str(hit.get("chunkIndex") or ""),
        hit.get("preview") or "",
    ])


def normalize_text(value: str) -> str:
    """
    功能描述：归一化文本以支持宽松匹配。
    参数描述：value 为原始文本。
    返回值描述：返回去空白、去常见编号符号并小写后的文本。
    """
    normalized = value.lower()
    normalized = re.sub(r"\s+", "", normalized)
    normalized = re.sub(r"[>›/\\|：:，,。.;；、“”\"'（）()\[\]【】#-]", "", normalized)
    normalized = re.sub(r"\d+(\.\d+)*", "", normalized)
    return normalized


def main() -> None:
    """
    功能描述：执行 reranker 微调数据构造流程。
    参数描述：无。
    返回值描述：无。
    """
    config = parse_args()
    results = load_results(config.results_path)
    records = build_dataset(
        results,
        max_negatives_per_positive=config.max_negatives_per_positive,
        random_seed=config.random_seed,
    )
    train_records, eval_records = split_records_by_case(
        records,
        eval_ratio=config.eval_ratio,
        random_seed=config.random_seed,
    )
    write_jsonl(config.output_dir / "reranker_train.jsonl", train_records)
    write_jsonl(config.output_dir / "reranker_eval.jsonl", eval_records)
    write_summary(
        config.output_dir / "reranker_dataset_summary.json",
        train_records=train_records,
        eval_records=eval_records,
        all_records=records,
        config=config,
    )
    print(
        "Reranker dataset built: "
        f"train={len(train_records)}, eval={len(eval_records)}, total={len(records)}"
    )


if __name__ == "__main__":
    main()
