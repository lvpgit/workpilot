import argparse
import json
import math
import random
from dataclasses import dataclass
from pathlib import Path
from typing import Any


DEFAULT_MODEL_PATH = Path("D:/models/bge-reranker-v2-m3")
DEFAULT_TRAIN_PATH = Path("fine_tuning/data/reranker_train.jsonl")
DEFAULT_EVAL_PATH = Path("fine_tuning/data/reranker_eval.jsonl")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/outputs/bge-reranker-v2-m3-workpilot")
DEFAULT_RANDOM_SEED = 42


@dataclass(frozen=True)
class TrainConfig:
    """功能描述：保存 pairwise reranker 微调脚本的训练配置。"""

    model_path: Path
    train_path: Path
    eval_path: Path
    output_dir: Path
    max_length: int
    batch_size: int
    epochs: int
    learning_rate: float
    weight_decay: float
    warmup_ratio: float
    random_seed: int
    max_train_steps: int | None
    device: str | None


def parse_args() -> TrainConfig:
    """
    功能描述：解析 reranker 微调命令行参数。
    参数描述：无。
    返回值描述：返回训练配置对象。
    """
    parser = argparse.ArgumentParser(
        description="Fine-tune a BGE-style reranker with pairwise positive/negative data.",
    )
    parser.add_argument("--model-path", type=Path, default=DEFAULT_MODEL_PATH)
    parser.add_argument("--train-path", type=Path, default=DEFAULT_TRAIN_PATH)
    parser.add_argument("--eval-path", type=Path, default=DEFAULT_EVAL_PATH)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUTPUT_DIR)
    parser.add_argument("--max-length", type=int, default=512)
    parser.add_argument("--batch-size", type=int, default=2)
    parser.add_argument("--epochs", type=int, default=1)
    parser.add_argument("--learning-rate", type=float, default=2e-5)
    parser.add_argument("--weight-decay", type=float, default=0.01)
    parser.add_argument("--warmup-ratio", type=float, default=0.1)
    parser.add_argument("--random-seed", type=int, default=DEFAULT_RANDOM_SEED)
    parser.add_argument(
        "--max-train-steps",
        type=int,
        default=None,
        help="Optional smoke-test limit. Example: --max-train-steps 5.",
    )
    parser.add_argument(
        "--device",
        type=str,
        default=None,
        help="Optional device override, such as cuda, cpu, or cuda:0.",
    )
    args = parser.parse_args()
    if args.max_length <= 0:
        raise ValueError("--max-length 必须大于 0")
    if args.batch_size <= 0:
        raise ValueError("--batch-size 必须大于 0")
    if args.epochs <= 0:
        raise ValueError("--epochs 必须大于 0")
    if args.learning_rate <= 0:
        raise ValueError("--learning-rate 必须大于 0")
    if not 0 <= args.warmup_ratio < 1:
        raise ValueError("--warmup-ratio 必须在 [0, 1) 范围内")
    if args.max_train_steps is not None and args.max_train_steps <= 0:
        raise ValueError("--max-train-steps 必须大于 0")
    return TrainConfig(
        model_path=args.model_path,
        train_path=args.train_path,
        eval_path=args.eval_path,
        output_dir=args.output_dir,
        max_length=args.max_length,
        batch_size=args.batch_size,
        epochs=args.epochs,
        learning_rate=args.learning_rate,
        weight_decay=args.weight_decay,
        warmup_ratio=args.warmup_ratio,
        random_seed=args.random_seed,
        max_train_steps=args.max_train_steps,
        device=args.device,
    )


def load_jsonl(path: Path) -> list[dict[str, Any]]:
    """
    功能描述：读取 jsonl 格式的 pairwise reranker 数据。
    参数描述：path 为 jsonl 文件路径。
    返回值描述：返回样本字典列表。
    """
    if not path.exists():
        raise FileNotFoundError(f"数据文件不存在：{path}")
    records: list[dict[str, Any]] = []
    with path.open("r", encoding="utf-8") as file:
        for line_number, line in enumerate(file, start=1):
            line = line.strip()
            if not line:
                continue
            record = json.loads(line)
            validate_record(record, path=path, line_number=line_number)
            records.append(record)
    if not records:
        raise ValueError(f"数据文件为空：{path}")
    return records


def validate_record(record: dict[str, Any], *, path: Path, line_number: int) -> None:
    """
    功能描述：校验单条 pairwise 样本是否包含训练所需字段。
    参数描述：record 为样本字典，path 和 line_number 用于错误定位。
    返回值描述：无；字段缺失时抛出异常。
    """
    required_fields = ["query", "positive", "negative"]
    missing_fields = [
        field
        for field in required_fields
        if not isinstance(record.get(field), str) or not record.get(field).strip()
    ]
    if missing_fields:
        raise ValueError(
            f"{path}:{line_number} 缺少必要字段或字段为空：{', '.join(missing_fields)}"
        )


def set_random_seed(seed: int) -> None:
    """
    功能描述：设置 Python 和 PyTorch 随机种子，降低实验波动。
    参数描述：seed 为随机种子。
    返回值描述：无。
    """
    import torch

    random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)


def resolve_device(device: str | None):
    """
    功能描述：选择训练设备，优先使用用户指定设备，其次自动选择 CUDA 或 CPU。
    参数描述：device 为可选设备名称。
    返回值描述：返回 torch.device 对象。
    """
    import torch

    if device:
        return torch.device(device)
    return torch.device("cuda" if torch.cuda.is_available() else "cpu")


def load_model_and_tokenizer(model_path: Path):
    """
    功能描述：加载 reranker 基础模型和 tokenizer。
    参数描述：model_path 为本地模型目录或 Hugging Face 模型名。
    返回值描述：返回 tokenizer 和 sequence classification 模型。
    """
    from transformers import AutoModelForSequenceClassification, AutoTokenizer

    tokenizer = AutoTokenizer.from_pretrained(
        str(model_path),
        trust_remote_code=True,
    )
    model = AutoModelForSequenceClassification.from_pretrained(
        str(model_path),
        trust_remote_code=True,
    )
    return tokenizer, model


def make_batches(
    records: list[dict[str, Any]],
    *,
    batch_size: int,
    rng: random.Random,
    shuffle: bool,
) -> list[list[dict[str, Any]]]:
    """
    功能描述：将样本列表切分为 batch。
    参数描述：records 为样本列表，batch_size 为批大小，rng 为随机数生成器，shuffle 表示是否打乱。
    返回值描述：返回 batch 列表。
    """
    items = list(records)
    if shuffle:
        rng.shuffle(items)
    return [
        items[index:index + batch_size]
        for index in range(0, len(items), batch_size)
    ]


def encode_pairs(tokenizer, batch: list[dict[str, Any]], key: str, *, max_length: int, device):
    """
    功能描述：将一个 batch 的 query-passage 对编码为模型输入。
    参数描述：tokenizer 为分词器，batch 为样本列表，key 为 positive 或 negative，max_length 为最大长度，device 为目标设备。
    返回值描述：返回已移动到目标设备的 tokenizer 输出。
    """
    queries = [record["query"] for record in batch]
    passages = [record[key] for record in batch]
    encoded = tokenizer(
        queries,
        passages,
        padding=True,
        truncation=True,
        max_length=max_length,
        return_tensors="pt",
    )
    return {
        name: tensor.to(device)
        for name, tensor in encoded.items()
    }


def compute_scores(model, encoded_inputs):
    """
    功能描述：调用 reranker 模型并抽取一维相关性分数。
    参数描述：model 为 sequence classification 模型，encoded_inputs 为 tokenizer 输出。
    返回值描述：返回形状为 batch_size 的分数张量。
    """
    outputs = model(**encoded_inputs)
    logits = outputs.logits
    if logits.ndim == 2 and logits.shape[-1] == 1:
        return logits.squeeze(-1)
    if logits.ndim == 2 and logits.shape[-1] > 1:
        return logits[:, -1]
    return logits.reshape(-1)


def pairwise_loss(positive_scores, negative_scores):
    """
    功能描述：计算 pairwise ranking loss，使 positive 分数高于 negative 分数。
    参数描述：positive_scores 和 negative_scores 为同 batch 的正负样本分数。
    返回值描述：返回标量 loss。
    """
    import torch.nn.functional as functional

    return -functional.logsigmoid(positive_scores - negative_scores).mean()


def build_optimizer_and_scheduler(model, *, config: TrainConfig, total_steps: int):
    """
    功能描述：创建 AdamW 优化器和线性 warmup 学习率调度器。
    参数描述：model 为待训练模型，config 为训练配置，total_steps 为总训练步数。
    返回值描述：返回 optimizer 和 scheduler。
    """
    from torch.optim import AdamW
    from transformers import get_linear_schedule_with_warmup

    optimizer = AdamW(
        model.parameters(),
        lr=config.learning_rate,
        weight_decay=config.weight_decay,
    )
    warmup_steps = math.floor(total_steps * config.warmup_ratio)
    scheduler = get_linear_schedule_with_warmup(
        optimizer,
        num_warmup_steps=warmup_steps,
        num_training_steps=total_steps,
    )
    return optimizer, scheduler


def train(config: TrainConfig) -> None:
    """
    功能描述：执行 pairwise reranker 微调、评估和模型保存流程。
    参数描述：config 为训练配置。
    返回值描述：无。
    """
    import torch

    set_random_seed(config.random_seed)
    train_records = load_jsonl(config.train_path)
    eval_records = load_jsonl(config.eval_path)
    tokenizer, model = load_model_and_tokenizer(config.model_path)
    device = resolve_device(config.device)
    model.to(device)

    steps_per_epoch = math.ceil(len(train_records) / config.batch_size)
    total_steps = steps_per_epoch * config.epochs
    if config.max_train_steps is not None:
        total_steps = min(total_steps, config.max_train_steps)
    optimizer, scheduler = build_optimizer_and_scheduler(
        model,
        config=config,
        total_steps=total_steps,
    )

    rng = random.Random(config.random_seed)
    global_step = 0
    for epoch in range(1, config.epochs + 1):
        model.train()
        epoch_losses: list[float] = []
        batches = make_batches(
            train_records,
            batch_size=config.batch_size,
            rng=rng,
            shuffle=True,
        )
        for batch in batches:
            positive_inputs = encode_pairs(
                tokenizer,
                batch,
                "positive",
                max_length=config.max_length,
                device=device,
            )
            negative_inputs = encode_pairs(
                tokenizer,
                batch,
                "negative",
                max_length=config.max_length,
                device=device,
            )
            positive_scores = compute_scores(model, positive_inputs)
            negative_scores = compute_scores(model, negative_inputs)
            loss = pairwise_loss(positive_scores, negative_scores)

            optimizer.zero_grad()
            loss.backward() # 反向传播
            torch.nn.utils.clip_grad_norm_(model.parameters(), max_norm=1.0)
            optimizer.step()
            scheduler.step()

            epoch_losses.append(float(loss.detach().cpu()))
            global_step += 1
            print(
                f"epoch={epoch} step={global_step}/{total_steps} "
                f"loss={epoch_losses[-1]:.6f}"
            )
            if config.max_train_steps is not None and global_step >= config.max_train_steps:
                break

        eval_metrics = evaluate(
            model,
            tokenizer,
            eval_records,
            batch_size=config.batch_size,
            max_length=config.max_length,
            device=device,
        )
        average_loss = sum(epoch_losses) / max(1, len(epoch_losses))
        print(
            f"epoch={epoch} trainLoss={average_loss:.6f} "
            f"evalPairwiseAccuracy={eval_metrics['pairwiseAccuracy']:.4f}"
        )
        if config.max_train_steps is not None and global_step >= config.max_train_steps:
            break

    save_model(config.output_dir, model, tokenizer, config=config)
    final_metrics = evaluate(
        model,
        tokenizer,
        eval_records,
        batch_size=config.batch_size,
        max_length=config.max_length,
        device=device,
    )
    write_metrics(config.output_dir / "eval_metrics.json", final_metrics)


def evaluate(
    model,
    tokenizer,
    records: list[dict[str, Any]],
    *,
    batch_size: int,
    max_length: int,
    device,
) -> dict[str, Any]:
    """
    功能描述：评估 reranker 在 pairwise 样本上是否能把 positive 排在 negative 前面。
    参数描述：model/tokenizer 为模型组件，records 为评估样本，batch_size/max_length/device 为推理配置。
    返回值描述：返回 pairwise accuracy、平均分差和样本数。
    """
    import torch

    model.eval()
    correct = 0
    total = 0
    margins: list[float] = []
    batches = make_batches(
        records,
        batch_size=batch_size,
        rng=random.Random(0),
        shuffle=False,
    )
    with torch.no_grad():
        for batch in batches:
            positive_inputs = encode_pairs(
                tokenizer,
                batch,
                "positive",
                max_length=max_length,
                device=device,
            )
            negative_inputs = encode_pairs(
                tokenizer,
                batch,
                "negative",
                max_length=max_length,
                device=device,
            )
            positive_scores = compute_scores(model, positive_inputs)
            negative_scores = compute_scores(model, negative_inputs)
            margins_tensor = positive_scores - negative_scores
            correct += int((margins_tensor > 0).sum().detach().cpu())
            total += len(batch)
            margins.extend([
                float(item)
                for item in margins_tensor.detach().cpu().tolist()
            ])
    return {
        "pairwiseAccuracy": correct / total if total else 0,
        "averageMargin": sum(margins) / max(1, len(margins)),
        "records": total,
    }


def save_model(output_dir: Path, model, tokenizer, *, config: TrainConfig) -> None:
    """
    功能描述：保存微调后的模型、tokenizer 和训练配置。
    参数描述：output_dir 为输出目录，model/tokenizer 为待保存对象，config 为训练配置。
    返回值描述：无。
    """
    output_dir.mkdir(parents=True, exist_ok=True)
    model.save_pretrained(str(output_dir))
    tokenizer.save_pretrained(str(output_dir))
    config_payload = {
        "modelPath": str(config.model_path),
        "trainPath": str(config.train_path),
        "evalPath": str(config.eval_path),
        "maxLength": config.max_length,
        "batchSize": config.batch_size,
        "epochs": config.epochs,
        "learningRate": config.learning_rate,
        "weightDecay": config.weight_decay,
        "warmupRatio": config.warmup_ratio,
        "randomSeed": config.random_seed,
        "maxTrainSteps": config.max_train_steps,
        "device": config.device,
    }
    (output_dir / "train_config.json").write_text(
        json.dumps(config_payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def write_metrics(path: Path, metrics: dict[str, Any]) -> None:
    """
    功能描述：写入 reranker 单独评估指标。
    参数描述：path 为指标文件路径，metrics 为指标字典。
    返回值描述：无。
    """
    path.write_text(
        json.dumps(metrics, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    print(f"eval metrics saved to {path}")


def main() -> None:
    """
    功能描述：解析参数并启动 pairwise reranker 微调。
    参数描述：无。
    返回值描述：无。
    """
    train(parse_args())


if __name__ == "__main__":
    main()
