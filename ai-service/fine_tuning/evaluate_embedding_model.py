import argparse
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from sentence_transformers import SentenceTransformer, util


DEFAULT_BASELINE_MODEL_PATH = Path("D:/models/bge-small-zh-v1.5")
DEFAULT_MODEL_PATH = Path("D:/models/workpilot-bge-small-zh-v1.5-embedding")
DEFAULT_EVAL_PAIRS_PATH = Path("fine_tuning/data/embedding_eval_pairs.jsonl")
DEFAULT_EVAL_TRIPLETS_PATH = Path("fine_tuning/data/embedding_eval_triplets.jsonl")
DEFAULT_OUTPUT_PATH = Path("fine_tuning/outputs/embedding_model_evaluation.json")


@dataclass(frozen=True)
class EmbeddingEvaluationConfig:
    """功能描述：保存 embedding 模型评估脚本的运行配置。"""

    model_path: Path
    baseline_model_path: Path | None
    eval_pairs_path: Path
    eval_triplets_path: Path
    output_path: Path
    batch_size: int
    max_seq_length: int
    use_cpu: bool


def parse_args() -> EmbeddingEvaluationConfig:
    """
    功能描述：解析 embedding 模型评估脚本的命令行参数。
    参数描述：无。
    返回值描述：返回评估配置对象。
    """
    parser = argparse.ArgumentParser(
        description="Evaluate one embedding model, optionally comparing with a baseline.",
    )
    parser.add_argument(
        "--model-path",
        type=Path,
        default=DEFAULT_MODEL_PATH,
        help="Fine-tuned embedding model path or Hugging Face model name.",
    )
    parser.add_argument(
        "--baseline-model-path",
        type=Path,
        default=DEFAULT_BASELINE_MODEL_PATH,
        help="Optional baseline embedding model path. Use empty string to disable baseline.",
    )
    parser.add_argument(
        "--eval-pairs",
        type=Path,
        default=DEFAULT_EVAL_PAIRS_PATH,
        help="Path to embedding_eval_pairs.jsonl.",
    )
    parser.add_argument(
        "--eval-triplets",
        type=Path,
        default=DEFAULT_EVAL_TRIPLETS_PATH,
        help="Path to embedding_eval_triplets.jsonl.",
    )
    parser.add_argument(
        "--output-path",
        type=Path,
        default=DEFAULT_OUTPUT_PATH,
        help="Path for evaluation JSON output.",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=16,
        help="Encoding batch size.",
    )
    parser.add_argument(
        "--max-seq-length",
        type=int,
        default=512,
        help="Maximum sequence length used by SentenceTransformer.",
    )
    parser.add_argument(
        "--use-cpu",
        action="store_true",
        help="Force CPU evaluation.",
    )
    args = parser.parse_args()
    if args.batch_size <= 0:
        raise ValueError("--batch-size 必须大于 0")
    if args.max_seq_length <= 0:
        raise ValueError("--max-seq-length 必须大于 0")
    baseline_model_path = args.baseline_model_path
    if baseline_model_path is not None and str(baseline_model_path).strip() == "":
        baseline_model_path = None
    return EmbeddingEvaluationConfig(
        model_path=args.model_path,
        baseline_model_path=baseline_model_path,
        eval_pairs_path=args.eval_pairs,
        eval_triplets_path=args.eval_triplets,
        output_path=args.output_path,
        batch_size=args.batch_size,
        max_seq_length=args.max_seq_length,
        use_cpu=args.use_cpu,
    )


def load_jsonl(path: Path) -> list[dict[str, Any]]:
    """
    功能描述：读取 jsonl 数据文件。
    参数描述：path 为 jsonl 文件路径。
    返回值描述：返回每行 JSON 解析后的字典列表。
    """
    if not path.exists():
        raise FileNotFoundError(f"数据文件不存在：{path}")
    records: list[dict[str, Any]] = []
    with path.open("r", encoding="utf-8") as file:
        for line_number, line in enumerate(file, start=1):
            line = line.strip()
            if not line:
                continue
            try:
                records.append(json.loads(line))
            except json.JSONDecodeError as error:
                raise ValueError(f"{path} 第 {line_number} 行不是合法 JSON") from error
    return records


def load_embedding_model(
    model_path: Path,
    *,
    max_seq_length: int,
    use_cpu: bool,
) -> SentenceTransformer:
    """
    功能描述：加载 SentenceTransformers embedding 模型并设置最大序列长度。
    参数描述：model_path 为模型目录或模型名，max_seq_length 为最大序列长度，use_cpu 表示是否强制使用 CPU。
    返回值描述：返回 SentenceTransformer 模型实例。
    """
    device = "cpu" if use_cpu else None
    try:
        model = SentenceTransformer(str(model_path), device=device)
    except OSError as error:
        raise OSError(
            f"无法加载 embedding 模型：{model_path}。请确认目录中包含 SentenceTransformers "
            "或 Transformers 可加载的模型文件。"
        ) from error
    model.max_seq_length = max_seq_length
    return model


def filter_pair_records(records: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """
    功能描述：过滤出包含 query 和 positive 的有效 pair 样本。
    参数描述：records 为原始 pair 样本列表。
    返回值描述：返回有效 pair 样本列表。
    """
    return [
        record
        for record in records
        if str(record.get("query") or "").strip()
        and str(record.get("positive") or "").strip()
    ]


def filter_triplet_records(records: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """
    功能描述：过滤出包含 query、positive 和 negative 的有效 triplet 样本。
    参数描述：records 为原始 triplet 样本列表。
    返回值描述：返回有效 triplet 样本列表。
    """
    return [
        record
        for record in records
        if str(record.get("query") or "").strip()
        and str(record.get("positive") or "").strip()
        and str(record.get("negative") or "").strip()
    ]


def evaluate_pairs(
    model: SentenceTransformer,
    records: list[dict[str, Any]],
    *,
    batch_size: int,
) -> dict[str, float]:
    """
    功能描述：评估 query-positive pair 的 cosine 相似度。
    参数描述：model 为 embedding 模型，records 为 pair 样本，batch_size 为编码批大小。
    返回值描述：返回 pair 数量、平均相似度、最低相似度和最高相似度。
    """
    valid_records = filter_pair_records(records)
    if not valid_records:
        return {
            "pairCount": 0.0,
            "averagePositiveCosine": 0.0,
            "minPositiveCosine": 0.0,
            "maxPositiveCosine": 0.0,
        }
    queries = [record["query"] for record in valid_records]
    positives = [record["positive"] for record in valid_records]
    query_embeddings = model.encode(
        queries,
        batch_size=batch_size,
        convert_to_tensor=True,
        show_progress_bar=False,
    )
    positive_embeddings = model.encode(
        positives,
        batch_size=batch_size,
        convert_to_tensor=True,
        show_progress_bar=False,
    )
    similarities = util.cos_sim(query_embeddings, positive_embeddings).diagonal()
    return {
        "pairCount": float(len(valid_records)),
        "averagePositiveCosine": float(similarities.mean().item()),
        "minPositiveCosine": float(similarities.min().item()),
        "maxPositiveCosine": float(similarities.max().item()),
    }


def evaluate_triplets(
    model: SentenceTransformer,
    records: list[dict[str, Any]],
    *,
    batch_size: int,
) -> dict[str, float]:
    """
    功能描述：评估 triplet 中 positive 是否比 negative 更接近 query。
    参数描述：model 为 embedding 模型，records 为 triplet 样本，batch_size 为编码批大小。
    返回值描述：返回 triplet 数量、准确率、平均正负相似度和平均 margin。
    """
    valid_records = filter_triplet_records(records)
    if not valid_records:
        return {
            "tripletCount": 0.0,
            "tripletAccuracy": 0.0,
            "averagePositiveCosine": 0.0,
            "averageNegativeCosine": 0.0,
            "averageTripletMargin": 0.0,
            "minTripletMargin": 0.0,
            "maxTripletMargin": 0.0,
        }
    queries = [record["query"] for record in valid_records]
    positives = [record["positive"] for record in valid_records]
    negatives = [record["negative"] for record in valid_records]
    query_embeddings = model.encode(
        queries,
        batch_size=batch_size,
        convert_to_tensor=True,
        show_progress_bar=False,
    )
    positive_embeddings = model.encode(
        positives,
        batch_size=batch_size,
        convert_to_tensor=True,
        show_progress_bar=False,
    )
    negative_embeddings = model.encode(
        negatives,
        batch_size=batch_size,
        convert_to_tensor=True,
        show_progress_bar=False,
    )
    positive_similarities = util.cos_sim(query_embeddings, positive_embeddings).diagonal()
    negative_similarities = util.cos_sim(query_embeddings, negative_embeddings).diagonal()
    margins = positive_similarities - negative_similarities
    accuracy = (margins > 0).float().mean()
    return {
        "tripletCount": float(len(valid_records)),
        "tripletAccuracy": float(accuracy.item()),
        "averagePositiveCosine": float(positive_similarities.mean().item()),
        "averageNegativeCosine": float(negative_similarities.mean().item()),
        "averageTripletMargin": float(margins.mean().item()),
        "minTripletMargin": float(margins.min().item()),
        "maxTripletMargin": float(margins.max().item()),
    }


def evaluate_model(
    model_path: Path,
    *,
    eval_pairs: list[dict[str, Any]],
    eval_triplets: list[dict[str, Any]],
    batch_size: int,
    max_seq_length: int,
    use_cpu: bool,
) -> dict[str, Any]:
    """
    功能描述：加载并评估单个 embedding 模型。
    参数描述：model_path 为模型路径，eval_pairs/eval_triplets 为评估数据，batch_size 为编码批大小，max_seq_length 为最大序列长度，use_cpu 表示是否强制使用 CPU。
    返回值描述：返回模型路径、向量维度和评估指标。
    """
    model = load_embedding_model(
        model_path,
        max_seq_length=max_seq_length,
        use_cpu=use_cpu,
    )
    return {
        "modelPath": str(model_path),
        "embeddingDimension": model.get_sentence_embedding_dimension(),
        "pairMetrics": evaluate_pairs(model, eval_pairs, batch_size=batch_size),
        "tripletMetrics": evaluate_triplets(model, eval_triplets, batch_size=batch_size),
    }


def build_comparison(
    *,
    baseline_result: dict[str, Any] | None,
    model_result: dict[str, Any],
) -> dict[str, float] | None:
    """
    功能描述：计算微调模型相对 baseline 的核心指标差值。
    参数描述：baseline_result 为基线模型评估结果，model_result 为当前模型评估结果。
    返回值描述：返回指标差值字典；若无基线则返回 None。
    """
    if baseline_result is None:
        return None
    baseline_pair = baseline_result["pairMetrics"]
    baseline_triplet = baseline_result["tripletMetrics"]
    model_pair = model_result["pairMetrics"]
    model_triplet = model_result["tripletMetrics"]
    return {
        "averagePositiveCosineDelta": (
            model_pair["averagePositiveCosine"]
            - baseline_pair["averagePositiveCosine"]
        ),
        "tripletAccuracyDelta": (
            model_triplet["tripletAccuracy"]
            - baseline_triplet["tripletAccuracy"]
        ),
        "averageTripletMarginDelta": (
            model_triplet["averageTripletMargin"]
            - baseline_triplet["averageTripletMargin"]
        ),
    }


def write_json(path: Path, payload: dict[str, Any]) -> None:
    """
    功能描述：将评估结果写入 JSON 文件。
    参数描述：path 为输出路径，payload 为评估结果对象。
    返回值描述：无。
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def run_evaluation(config: EmbeddingEvaluationConfig) -> dict[str, Any]:
    """
    功能描述：执行 embedding 模型评估，并在有 baseline 时输出对比结果。
    参数描述：config 为评估配置。
    返回值描述：返回完整评估结果。
    """
    eval_pairs = load_jsonl(config.eval_pairs_path)
    eval_triplets = load_jsonl(config.eval_triplets_path)
    baseline_result = None
    if config.baseline_model_path is not None:
        baseline_result = evaluate_model(
            config.baseline_model_path,
            eval_pairs=eval_pairs,
            eval_triplets=eval_triplets,
            batch_size=config.batch_size,
            max_seq_length=config.max_seq_length,
            use_cpu=config.use_cpu,
        )
    model_result = evaluate_model(
        config.model_path,
        eval_pairs=eval_pairs,
        eval_triplets=eval_triplets,
        batch_size=config.batch_size,
        max_seq_length=config.max_seq_length,
        use_cpu=config.use_cpu,
    )
    result = {
        "config": {
            "modelPath": str(config.model_path),
            "baselineModelPath": (
                str(config.baseline_model_path)
                if config.baseline_model_path is not None
                else None
            ),
            "evalPairsPath": str(config.eval_pairs_path),
            "evalTripletsPath": str(config.eval_triplets_path),
            "outputPath": str(config.output_path),
            "batchSize": config.batch_size,
            "maxSeqLength": config.max_seq_length,
            "useCpu": config.use_cpu,
        },
        "baseline": baseline_result,
        "model": model_result,
        "comparison": build_comparison(
            baseline_result=baseline_result,
            model_result=model_result,
        ),
    }
    write_json(config.output_path, result)
    return result


def main() -> None:
    """
    功能描述：命令行入口，执行 embedding 模型评估并打印结果。
    参数描述：无。
    返回值描述：无。
    """
    config = parse_args()
    result = run_evaluation(config)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
