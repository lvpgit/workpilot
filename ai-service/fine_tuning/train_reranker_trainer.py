import argparse
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any, override

import numpy as np
import torch
from torch.utils.data import Dataset
from transformers import (
    AutoModelForSequenceClassification,
    AutoTokenizer,
    Trainer,
    TrainingArguments,
    set_seed,
)


DEFAULT_MODEL_PATH = Path("D:/models/bge-reranker-v2-m3")
DEFAULT_TRAIN_PATH = Path("fine_tuning/data/reranker_train.jsonl")
DEFAULT_EVAL_PATH = Path("fine_tuning/data/reranker_eval.jsonl")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/outputs/bge-reranker-v2-m3-workpilot-trainer")
DEFAULT_RANDOM_SEED = 42


@dataclass(frozen=True)
class TrainerRunConfig:
    """功能描述：保存 Transformers Trainer 版 reranker 微调脚本的运行配置。"""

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
    use_cpu: bool
    skip_save_model: bool


class PairwiseRerankerDataset(Dataset):
    """功能描述：将 pairwise jsonl 记录包装为 PyTorch Dataset。"""

    def __init__(self, records: list[dict[str, Any]]) -> None:
        """
        功能描述：初始化 pairwise reranker 数据集。
        参数描述：records 为包含 query、positive、negative 的样本列表。
        返回值描述：无。
        """
        self.records = records

    def __len__(self) -> int:
        """
        功能描述：返回数据集样本数量。
        参数描述：无。
        返回值描述：返回 records 长度。
        """
        return len(self.records)

    def __getitem__(self, index: int) -> dict[str, str]:
        """
        功能描述：按索引返回单条 pairwise 样本。
        参数描述：index 为样本下标。
        返回值描述：返回包含 query、positive、negative 的字典。
        """
        record = self.records[index]
        return {
            "query": record["query"],
            "positive": record["positive"],
            "negative": record["negative"],
        }


@dataclass
class PairwiseDataCollator:
    """功能描述：将原始文本 batch 编码为 Trainer 可传入模型的 tensor batch。"""

    tokenizer: Any
    max_length: int

    def __call__(self, features: list[dict[str, str]]) -> dict[str, torch.Tensor]:
        """
        功能描述：把 query-positive 和 query-negative 两组句对分别 tokenizer 编码。
        参数描述：features 为 Dataset 返回的样本列表。本次训练时的一批数据
        返回值描述：返回带 positive_ 和 negative_ 前缀的 tensor 字典。
        """
        queries = [feature["query"] for feature in features]
        positives = [feature["positive"] for feature in features]
        negatives = [feature["negative"] for feature in features]
        positive_inputs = self.tokenizer(
            queries,
            positives,
            padding=True,
            truncation=True,
            max_length=self.max_length,
            return_tensors="pt",
        )
        negative_inputs = self.tokenizer(
            queries,
            negatives,
            padding=True,
            truncation=True,
            max_length=self.max_length,
            return_tensors="pt",
        )
        batch: dict[str, torch.Tensor] = {}
        for name, tensor in positive_inputs.items():
            batch[f"positive_{name}"] = tensor
        for name, tensor in negative_inputs.items():
            batch[f"negative_{name}"] = tensor
        return batch


class PairwiseRerankerTrainer(Trainer):
    """功能描述：为 pairwise reranker 自定义 Trainer 的 loss 和 evaluation 输出。"""

    def _extract_model_inputs(
        self,
        inputs: dict[str, torch.Tensor],
        *,
        prefix: str,
    ) -> dict[str, torch.Tensor]:
        """
        功能描述：从 Trainer batch 中抽取 positive 或 negative 的模型输入。
        参数描述：inputs 为完整 batch，prefix 为 positive 或 negative。
        返回值描述：返回去掉前缀后的模型输入字典。
        """
        prefix_text = f"{prefix}_"
        return {
            key.removeprefix(prefix_text): value
            for key, value in inputs.items()
            if key.startswith(prefix_text)
        }

    def _compute_scores(self, model, encoded_inputs: dict[str, torch.Tensor]) -> torch.Tensor:
        """
        功能描述：执行模型前向传播并从 logits 中抽取一维相关性分数。
        参数描述：model 为 reranker 模型，encoded_inputs 为 tokenizer 后的模型输入。
        返回值描述：返回形状为 batch_size 的分数张量。
        """
        outputs = model(**encoded_inputs)
        logits = outputs.logits
        if logits.ndim == 2 and logits.shape[-1] == 1:
            return logits.squeeze(-1)
        if logits.ndim == 2 and logits.shape[-1] > 1:
            return logits[:, -1]
        return logits.reshape(-1)

    def _compute_pairwise(
        self,
        model,
        inputs: dict[str, torch.Tensor],
    ) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor, torch.Tensor]:
        """
        功能描述：计算 pairwise loss、正样本分数、负样本分数和分数差。
        参数描述：model 为 reranker 模型，inputs 为 Trainer 准备后的 batch。
        返回值描述：返回 loss、positive_scores、negative_scores、margins。
        """
        positive_inputs = self._extract_model_inputs(inputs, prefix="positive")
        negative_inputs = self._extract_model_inputs(inputs, prefix="negative")
        positive_scores = self._compute_scores(model, positive_inputs)
        negative_scores = self._compute_scores(model, negative_inputs)
        margins = positive_scores - negative_scores  # 当前正负样本的分数差
        loss = -torch.nn.functional.logsigmoid(margins).mean()
        return loss, positive_scores, negative_scores, margins

    # 覆盖 Trainer 默认 loss
    @override
    def compute_loss(
        self,
        model,
        inputs: dict[str, torch.Tensor],
        return_outputs: bool = False,
        num_items_in_batch: int | None = None,
    ):
        """
        功能描述：覆盖 Trainer 默认 loss，改为 pairwise ranking loss。
        参数描述：model 为待训练模型，inputs 为 batch，return_outputs 表示是否返回额外输出，num_items_in_batch 为 Trainer 兼容参数。
        返回值描述：返回 loss，或返回 loss 与输出字典。
        """
        loss, positive_scores, negative_scores, margins = self._compute_pairwise(model, inputs)
        if return_outputs:
            return loss, {
                "positive_scores": positive_scores,
                "negative_scores": negative_scores,
                "logits": margins,
            }
        return loss

    # 覆盖 Trainer evaluation 步骤，结果交给commpute_metrics
    @override
    def prediction_step(
        self,
        model,
        inputs: dict[str, torch.Tensor],
        prediction_loss_only: bool,
        ignore_keys: list[str] | None = None,
    ):
        """
        功能描述：覆盖 Trainer evaluation 步骤，返回 margin 作为预测值、全 1 标签作为排序正确目标。
        参数描述：model 为评估模型，inputs 为 batch，prediction_loss_only 表示是否只返回 loss，ignore_keys 为兼容参数。
        返回值描述：返回 loss、margins、labels。
        """
        inputs = self._prepare_inputs(inputs)
        with torch.no_grad():
            loss, _, _, margins = self._compute_pairwise(model, inputs)
        if prediction_loss_only:
            return loss.detach(), None, None
        labels = torch.ones_like(margins)
        return loss.detach(), margins.detach(), labels.detach()


def parse_args() -> TrainerRunConfig:
    """
    功能描述：解析 Transformers Trainer 版 reranker 微调命令行参数。
    参数描述：无。
    返回值描述：返回 TrainerRunConfig。
    """
    parser = argparse.ArgumentParser(
        description="Fine-tune a BGE-style reranker with Transformers Trainer.",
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
    parser.add_argument("--max-train-steps", type=int, default=None)
    parser.add_argument("--use-cpu", action="store_true")
    parser.add_argument(
        "--skip-save-model",
        action="store_true",
        help="Run training/evaluation without saving full model weights.",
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
    return TrainerRunConfig(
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
        use_cpu=args.use_cpu,
        skip_save_model=args.skip_save_model,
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
    功能描述：校验 pairwise 样本是否包含 query、positive、negative。
    参数描述：record 为单条样本，path 和 line_number 用于错误定位。
    返回值描述：无；字段不合法时抛出异常。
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


def load_model_and_tokenizer(model_path: Path):
    """
    功能描述：加载 reranker 基础模型和 tokenizer。
    参数描述：model_path 为本地模型目录或 Hugging Face 模型名。
    返回值描述：返回 tokenizer 和 sequence classification 模型。
    """
    tokenizer = AutoTokenizer.from_pretrained(
        str(model_path),
        trust_remote_code=True,
    )
    model = AutoModelForSequenceClassification.from_pretrained(
        str(model_path),
        trust_remote_code=True,
    )
    return tokenizer, model


def compute_metrics(eval_prediction) -> dict[str, float]:
    """
    功能描述：根据 Trainer evaluation 返回的 margin 计算 pairwise accuracy 和平均分差。
    参数描述：eval_prediction 为 Trainer 传入的预测结果对象。
    返回值描述：返回 pairwiseAccuracy、averageMargin、records。
    """
    margins = np.asarray(eval_prediction.predictions).reshape(-1)
    accuracy = float(np.mean(margins > 0)) if margins.size else 0.0
    average_margin = float(np.mean(margins)) if margins.size else 0.0
    return {
        "pairwiseAccuracy": accuracy,
        "averageMargin": average_margin,
        "records": float(margins.size),
    }


def build_training_arguments(config: TrainerRunConfig) -> TrainingArguments:
    """
    功能描述：创建 Transformers TrainingArguments。
    参数描述：config 为 Trainer 版运行配置。
    返回值描述：返回 TrainingArguments 对象。
    """
    # 标注说明：
    # - 必须：当前脚本正常训练或保持自定义 pairwise batch 语义所必需。
    # - 建议：不是 Trainer 必填，但训练实验中强烈建议显式配置。
    # - 可选：用于控制日志、保存、设备等工程行为，可按需要调整。
    return TrainingArguments(
        # 必须：Trainer 的输出目录，用于保存日志、指标、checkpoint 或最终模型。
        output_dir=str(config.output_dir),
        # 可选：允许覆盖已有输出目录，方便重复烟测和实验。
        overwrite_output_dir=True,
        # 建议：声明执行训练；当前脚本会显式调用 trainer.train()。
        do_train=True,
        # 建议：声明执行评估；当前脚本会显式调用 trainer.evaluate()。
        do_eval=True,
        # 建议：每个 epoch 结束后自动评估一次，用于观察训练过程中的 pairwise 指标。
        eval_strategy="epoch",
        # 可选：关闭 Trainer 自动 checkpoint 保存，避免学习/烟测阶段产生大量大文件。
        save_strategy="no",
        # 必须：训练 batch size，决定每个设备每步处理多少条 pairwise 样本。
        per_device_train_batch_size=config.batch_size,
        # 必须：评估 batch size，决定每个设备每步评估多少条 pairwise 样本。
        per_device_eval_batch_size=config.batch_size,
        # 必须：训练轮数；当 max_steps 为正数时，Trainer 会优先按 max_steps 停止。
        num_train_epochs=config.epochs,
        # 可选：限制最大训练步数，主要用于 1 step 烟测；-1 表示不限制。
        max_steps=config.max_train_steps or -1,
        # 必须：学习率，控制 optimizer 每步更新参数的基础步长。
        learning_rate=config.learning_rate,
        # 建议：权重衰减，用于正则化，降低过拟合风险。
        weight_decay=config.weight_decay,
        # 建议：warmup 比例，训练前期逐步升高学习率，避免一开始更新过猛。
        warmup_ratio=config.warmup_ratio,
        # 建议：梯度裁剪阈值，避免梯度过大导致训练不稳定。
        max_grad_norm=1.0,
        # 建议：模型训练随机种子，降低实验波动。
        seed=config.random_seed,
        # 建议：数据采样随机种子，控制 dataloader/shuffle 等数据相关随机性。
        data_seed=config.random_seed,
        # 必须：保留 positive_* / negative_* 自定义字段，否则 Trainer 可能删除非标准输入列。
        remove_unused_columns=False,
        # 可选：日志打印间隔；学习阶段设为 1，方便观察每一步 loss。
        logging_steps=1,
        # 可选：关闭 wandb、tensorboard 等外部上报，保持本地实验轻量。
        report_to=[],
        # 可选：强制使用 CPU；默认 false 时 Trainer 会自动使用可用 CUDA。
        use_cpu=config.use_cpu,
    )


def save_run_config(path: Path, config: TrainerRunConfig) -> None:
    """
    功能描述：保存 Trainer 版训练配置，便于复现实验。
    参数描述：path 为输出路径，config 为运行配置。
    返回值描述：无。
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "modelPath": str(config.model_path),
        "trainPath": str(config.train_path),
        "evalPath": str(config.eval_path),
        "outputDir": str(config.output_dir),
        "maxLength": config.max_length,
        "batchSize": config.batch_size,
        "epochs": config.epochs,
        "learningRate": config.learning_rate,
        "weightDecay": config.weight_decay,
        "warmupRatio": config.warmup_ratio,
        "randomSeed": config.random_seed,
        "maxTrainSteps": config.max_train_steps,
        "useCpu": config.use_cpu,
        "skipSaveModel": config.skip_save_model,
    }
    path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def run_training(config: TrainerRunConfig) -> None:
    """
    功能描述：执行 Transformers Trainer 版 pairwise reranker 微调流程。
    参数描述：config 为运行配置。
    返回值描述：无。
    """
    set_seed(config.random_seed)
    train_records = load_jsonl(config.train_path)
    eval_records = load_jsonl(config.eval_path)
    tokenizer, model = load_model_and_tokenizer(config.model_path)
    trainer = PairwiseRerankerTrainer(
        model=model,
        args=build_training_arguments(config),
        train_dataset=PairwiseRerankerDataset(train_records),
        eval_dataset=PairwiseRerankerDataset(eval_records),
        data_collator=PairwiseDataCollator(
            tokenizer=tokenizer,
            max_length=config.max_length,
        ),
        compute_metrics=compute_metrics,
    )
    trainer.train()
    metrics = trainer.evaluate()
    config.output_dir.mkdir(parents=True, exist_ok=True)
    trainer.save_metrics("eval", metrics)
    save_run_config(config.output_dir / "trainer_run_config.json", config)
    if not config.skip_save_model:
        trainer.save_model(str(config.output_dir))
        tokenizer.save_pretrained(str(config.output_dir))


def main() -> None:
    """
    功能描述：解析命令行参数并启动 Trainer 版 reranker 微调。
    参数描述：无。
    返回值描述：无。
    """
    run_training(parse_args())


if __name__ == "__main__":
    main()
