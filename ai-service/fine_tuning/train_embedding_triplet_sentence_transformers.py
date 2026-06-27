import argparse
import json
import os
import random
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import torch
from sentence_transformers import InputExample, SentenceTransformer, losses, util
from torch.utils.data import DataLoader


DEFAULT_MODEL_PATH = Path("D:/models/bge-small-zh-v1.5")
DEFAULT_TRAIN_TRIPLETS_PATH = Path("fine_tuning/data/embedding_train_triplets.jsonl")
DEFAULT_EVAL_PAIRS_PATH = Path("fine_tuning/data/embedding_eval_pairs.jsonl")
DEFAULT_EVAL_TRIPLETS_PATH = Path("fine_tuning/data/embedding_eval_triplets.jsonl")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/outputs/bge-small-zh-v1.5-workpilot-embedding-triplet")
DEFAULT_RANDOM_SEED = 42


@dataclass(frozen=True)
class TripletEmbeddingTrainingConfig:
    """功能描述：保存 SentenceTransformers triplet embedding 微调脚本的运行配置。"""

    model_path: Path
    train_triplets_path: Path
    eval_pairs_path: Path
    eval_triplets_path: Path
    output_dir: Path
    batch_size: int
    epochs: int
    learning_rate: float
    weight_decay: float
    warmup_ratio: float
    triplet_margin: float
    max_seq_length: int
    random_seed: int
    max_train_steps: int | None
    use_cpu: bool
    skip_save_model: bool


def parse_args() -> TripletEmbeddingTrainingConfig:
    """
    功能描述：解析 TripletLoss embedding 微调脚本的命令行参数。
    参数描述：无。
    返回值描述：返回训练配置对象。
    """
    parser = argparse.ArgumentParser(
        description="Fine-tune an embedding model with SentenceTransformers TripletLoss.",
    )
    parser.add_argument(
        "--model-path",
        type=Path,
        default=DEFAULT_MODEL_PATH,
        help="Base embedding model path or Hugging Face model name.",
    )
    parser.add_argument(
        "--train-triplets",
        type=Path,
        default=DEFAULT_TRAIN_TRIPLETS_PATH,
        help="Path to embedding_train_triplets.jsonl.",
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
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Directory for the fine-tuned embedding model and metrics.",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=8,
        help="Training batch size.",
    )
    parser.add_argument(
        "--epochs",
        type=int,
        default=1,
        help="Number of training epochs.",
    )
    parser.add_argument(
        "--learning-rate",
        type=float,
        default=2e-5,
        help="Optimizer learning rate.",
    )
    parser.add_argument(
        "--weight-decay",
        type=float,
        default=0.01,
        help="Optimizer weight decay.",
    )
    parser.add_argument(
        "--warmup-ratio",
        type=float,
        default=0.1,
        help="Ratio of total training steps used for warmup.",
    )
    parser.add_argument(
        "--triplet-margin",
        type=float,
        default=0.05,
        help="Cosine distance margin used by TripletLoss.",
    )
    parser.add_argument(
        "--max-seq-length",
        type=int,
        default=512,
        help="Maximum sequence length used by SentenceTransformer.",
    )
    parser.add_argument(
        "--random-seed",
        type=int,
        default=DEFAULT_RANDOM_SEED,
        help="Random seed.",
    )
    parser.add_argument(
        "--max-train-steps",
        type=int,
        default=None,
        help="Optional max training steps for smoke tests.",
    )
    parser.add_argument(
        "--use-cpu",
        action="store_true",
        help="Force CPU training.",
    )
    parser.add_argument(
        "--skip-save-model",
        action="store_true",
        help="Skip saving the trained model, useful for smoke tests.",
    )
    args = parser.parse_args()
    if args.batch_size <= 0:
        raise ValueError("--batch-size 必须大于 0")
    if args.epochs <= 0:
        raise ValueError("--epochs 必须大于 0")
    if args.max_seq_length <= 0:
        raise ValueError("--max-seq-length 必须大于 0")
    if args.triplet_margin <= 0:
        raise ValueError("--triplet-margin 必须大于 0")
    if args.max_train_steps is not None and args.max_train_steps <= 0:
        raise ValueError("--max-train-steps 必须大于 0")
    if not 0 <= args.warmup_ratio < 1:
        raise ValueError("--warmup-ratio 必须大于等于 0 且小于 1")
    return TripletEmbeddingTrainingConfig(
        model_path=args.model_path,
        train_triplets_path=args.train_triplets,
        eval_pairs_path=args.eval_pairs,
        eval_triplets_path=args.eval_triplets,
        output_dir=args.output_dir,
        batch_size=args.batch_size,
        epochs=args.epochs,
        learning_rate=args.learning_rate,
        weight_decay=args.weight_decay,
        warmup_ratio=args.warmup_ratio,
        triplet_margin=args.triplet_margin,
        max_seq_length=args.max_seq_length,
        random_seed=args.random_seed,
        max_train_steps=args.max_train_steps,
        use_cpu=args.use_cpu,
        skip_save_model=args.skip_save_model,
    )


def disable_wandb_prompt() -> None:
    """
    功能描述：默认关闭 Weights & Biases 交互提示，避免训练脚本在命令行等待账号选择。
    参数描述：无。
    返回值描述：无。
    """
    os.environ.setdefault("WANDB_MODE", "disabled")


def set_random_seed(seed: int) -> None:
    """
    功能描述：设置 Python 和 PyTorch 随机种子，降低训练样本顺序和初始化的随机性。
    参数描述：seed 为随机种子。
    返回值描述：无。
    """
    random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)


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


def build_triplet_examples(records: list[dict[str, Any]]) -> list[InputExample]:
    """
    功能描述：将 query-positive-negative 样本转换为 SentenceTransformers TripletLoss 使用的 InputExample。
    参数描述：records 为包含 query、positive 和 negative 字段的样本列表。
    返回值描述：返回 texts=[anchor, positive, negative] 的 InputExample 列表。
    """
    examples: list[InputExample] = []
    for record in records:
        query = str(record.get("query") or "").strip()
        positive = str(record.get("positive") or "").strip()
        negative = str(record.get("negative") or "").strip()
        if query and positive and negative:
            examples.append(InputExample(texts=[query, positive, negative]))
    if not examples:
        raise ValueError("未构造出任何 triplet InputExample，请检查训练数据")
    return examples


def load_embedding_model(config: TripletEmbeddingTrainingConfig) -> SentenceTransformer:
    """
    功能描述：加载基础 embedding 模型并设置最大序列长度。
    参数描述：config 为训练配置。
    返回值描述：返回 SentenceTransformer 模型实例。
    """
    device = "cpu" if config.use_cpu else None
    try:
        model = SentenceTransformer(str(config.model_path), device=device)
    except OSError as error:
        raise OSError(
            "无法加载 embedding 模型。请确认 --model-path 指向 SentenceTransformers/Transformers "
            "可加载的 embedding 模型目录，目录中通常需要 config.json 和 model.safetensors "
            "或 pytorch_model.bin。"
        ) from error
    model.max_seq_length = config.max_seq_length
    return model


def calculate_warmup_steps(
    *,
    train_examples: list[InputExample],
    batch_size: int,
    epochs: int,
    warmup_ratio: float,
    max_train_steps: int | None,
) -> int:
    """
    功能描述：根据样本数、batch size、epoch 和 warmup 比例计算 warmup steps。
    参数描述：train_examples 为训练样本，batch_size 为批大小，epochs 为轮数，warmup_ratio 为预热比例，max_train_steps 为烟测步数上限。
    返回值描述：返回 warmup steps。
    """
    steps_per_epoch = max(1, (len(train_examples) + batch_size - 1) // batch_size)
    total_steps = (max_train_steps or steps_per_epoch) * (1 if max_train_steps else epochs)
    return int(total_steps * warmup_ratio)


def evaluate_pairs(
    model: SentenceTransformer,
    records: list[dict[str, Any]],
    *,
    batch_size: int,
) -> dict[str, float]:
    """
    功能描述：评估 query-positive pair 的平均 cosine 相似度。
    参数描述：model 为 embedding 模型，records 为 eval pair 样本，batch_size 为编码批大小。
    返回值描述：返回 pair 数量和平均正样本相似度。
    """
    valid_records = [
        record
        for record in records
        if str(record.get("query") or "").strip()
        and str(record.get("positive") or "").strip()
    ]
    if not valid_records:
        return {"pairCount": 0.0, "averagePositiveCosine": 0.0}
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
    }


def evaluate_triplets(
    model: SentenceTransformer,
    records: list[dict[str, Any]],
    *,
    batch_size: int,
) -> dict[str, float]:
    """
    功能描述：评估 triplet 中 positive 是否比 negative 更接近 query。
    参数描述：model 为 embedding 模型，records 为 eval triplet 样本，batch_size 为编码批大小。
    返回值描述：返回 triplet 数量、pairwise accuracy 和平均相似度 margin。
    """
    valid_records = [
        record
        for record in records
        if str(record.get("query") or "").strip()
        and str(record.get("positive") or "").strip()
        and str(record.get("negative") or "").strip()
    ]
    if not valid_records:
        return {
            "tripletCount": 0.0,
            "tripletAccuracy": 0.0,
            "averageTripletMargin": 0.0,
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
        "averageTripletMargin": float(margins.mean().item()),
    }


def evaluate_model(
    model: SentenceTransformer,
    *,
    eval_pairs: list[dict[str, Any]],
    eval_triplets: list[dict[str, Any]],
    batch_size: int,
) -> dict[str, float]:
    """
    功能描述：执行 embedding 微调的轻量评估。
    参数描述：model 为 embedding 模型，eval_pairs 为 pair 评估集，eval_triplets 为 triplet 评估集，batch_size 为编码批大小。
    返回值描述：返回合并后的评估指标字典。
    """
    return {
        **evaluate_pairs(model, eval_pairs, batch_size=batch_size),
        **evaluate_triplets(model, eval_triplets, batch_size=batch_size),
    }


def write_json(path: Path, payload: dict[str, Any]) -> None:
    """
    功能描述：将字典对象写入 JSON 文件。
    参数描述：path 为输出路径，payload 为待写入对象。
    返回值描述：无。
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def train(config: TripletEmbeddingTrainingConfig) -> dict[str, Any]:
    """
    功能描述：执行 SentenceTransformers TripletLoss embedding 微调和轻量评估。
    参数描述：config 为训练配置。
    返回值描述：返回训练前后评估结果和运行配置。
    """
    disable_wandb_prompt()
    set_random_seed(config.random_seed)
    train_triplets = load_jsonl(config.train_triplets_path)
    eval_pairs = load_jsonl(config.eval_pairs_path)
    eval_triplets = load_jsonl(config.eval_triplets_path)
    train_examples = build_triplet_examples(train_triplets)
    train_dataloader = DataLoader(
        train_examples,
        shuffle=True,
        batch_size=config.batch_size,
    )

    model = load_embedding_model(config)
    train_loss = losses.TripletLoss(
        model=model,
        distance_metric=losses.TripletDistanceMetric.COSINE,
        triplet_margin=config.triplet_margin,
    )
    warmup_steps = calculate_warmup_steps(
        train_examples=train_examples,
        batch_size=config.batch_size,
        epochs=config.epochs,
        warmup_ratio=config.warmup_ratio,
        max_train_steps=config.max_train_steps,
    )
    before_metrics = evaluate_model(
        model,
        eval_pairs=eval_pairs,
        eval_triplets=eval_triplets,
        batch_size=config.batch_size,
    )

    output_path = None if config.skip_save_model else str(config.output_dir)
    model.fit(
        train_objectives=[(train_dataloader, train_loss)],
        epochs=1 if config.max_train_steps else config.epochs,
        steps_per_epoch=config.max_train_steps,
        warmup_steps=warmup_steps,
        optimizer_params={"lr": config.learning_rate},
        weight_decay=config.weight_decay,
        output_path=output_path,
        save_best_model=False,
        show_progress_bar=True,
    )

    after_metrics = evaluate_model(
        model,
        eval_pairs=eval_pairs,
        eval_triplets=eval_triplets,
        batch_size=config.batch_size,
    )
    result = {
        "config": {
            "modelPath": str(config.model_path),
            "trainTripletsPath": str(config.train_triplets_path),
            "evalPairsPath": str(config.eval_pairs_path),
            "evalTripletsPath": str(config.eval_triplets_path),
            "outputDir": str(config.output_dir),
            "batchSize": config.batch_size,
            "epochs": config.epochs,
            "learningRate": config.learning_rate,
            "weightDecay": config.weight_decay,
            "warmupRatio": config.warmup_ratio,
            "warmupSteps": warmup_steps,
            "tripletMargin": config.triplet_margin,
            "tripletDistanceMetric": "cosine",
            "maxSeqLength": config.max_seq_length,
            "randomSeed": config.random_seed,
            "maxTrainSteps": config.max_train_steps,
            "useCpu": config.use_cpu,
            "skipSaveModel": config.skip_save_model,
        },
        "dataset": {
            "trainTriplets": len(train_triplets),
            "evalPairs": len(eval_pairs),
            "evalTriplets": len(eval_triplets),
            "trainExamples": len(train_examples),
        },
        "before": before_metrics,
        "after": after_metrics,
    }
    write_json(config.output_dir / "embedding_triplet_train_results.json", result)
    return result


def main() -> None:
    """
    功能描述：命令行入口，执行 TripletLoss embedding 微调脚本并打印训练结果。
    参数描述：无。
    返回值描述：无。
    """
    config = parse_args()
    result = train(config)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
