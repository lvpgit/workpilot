import argparse
import json
from dataclasses import dataclass
from pathlib import Path

from peft import LoraConfig, TaskType, get_peft_model
from transformers import AutoModelForSequenceClassification, AutoTokenizer, set_seed

from train_reranker_trainer import (
    PairwiseDataCollator,
    PairwiseRerankerDataset,
    PairwiseRerankerTrainer,
    build_training_arguments,
    compute_metrics,
    load_jsonl,
)


DEFAULT_MODEL_PATH = Path("D:/models/bge-reranker-v2-m3")
DEFAULT_TRAIN_PATH = Path("fine_tuning/data/reranker_train.jsonl")
DEFAULT_EVAL_PATH = Path("fine_tuning/data/reranker_eval.jsonl")
DEFAULT_OUTPUT_DIR = Path("fine_tuning/outputs/bge-reranker-v2-m3-workpilot-lora")
DEFAULT_RANDOM_SEED = 42
DEFAULT_TARGET_MODULES = ["query", "value"]


@dataclass(frozen=True)
class LoraRunConfig:
    """功能描述：保存 LoRA 版 reranker 微调脚本的运行配置。"""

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
    lora_r: int
    lora_alpha: int
    lora_dropout: float
    target_modules: list[str]
    modules_to_save: list[str]


def parse_args() -> LoraRunConfig:
    """
    功能描述：解析 LoRA 版 reranker 微调命令行参数。
    参数描述：无。
    返回值描述：返回 LoraRunConfig。
    """
    parser = argparse.ArgumentParser(
        description="Fine-tune a BGE-style reranker with PEFT LoRA.",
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
        help="Run training/evaluation without saving LoRA adapter weights.",
    )
    parser.add_argument(
        "--lora-r",
        type=int,
        default=8,
        help="LoRA rank. Larger values add more trainable adapter parameters.",
    )
    parser.add_argument(
        "--lora-alpha",
        type=int,
        default=16,
        help="LoRA scaling factor.",
    )
    parser.add_argument(
        "--lora-dropout",
        type=float,
        default=0.05,
        help="Dropout applied on the LoRA branch.",
    )
    parser.add_argument(
        "--target-modules",
        nargs="+",
        default=DEFAULT_TARGET_MODULES,
        help="Linear module names to inject LoRA into. Example: query value.",
    )
    parser.add_argument(
        "--modules-to-save",
        nargs="*",
        default=[],
        help="Extra modules kept trainable and saved with the adapter.",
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
    if args.lora_r <= 0:
        raise ValueError("--lora-r 必须大于 0")
    if args.lora_alpha <= 0:
        raise ValueError("--lora-alpha 必须大于 0")
    if not 0 <= args.lora_dropout < 1:
        raise ValueError("--lora-dropout 必须在 [0, 1) 范围内")
    if not args.target_modules:
        raise ValueError("--target-modules 至少需要指定一个模块名")
    return LoraRunConfig(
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
        lora_r=args.lora_r,
        lora_alpha=args.lora_alpha,
        lora_dropout=args.lora_dropout,
        target_modules=list(args.target_modules),
        modules_to_save=list(args.modules_to_save or []),
    )


def load_lora_model_and_tokenizer(config: LoraRunConfig):
    """
    功能描述：加载基础 reranker，并在指定线性层上注入 LoRA adapter。
    参数描述：config 为 LoRA 版运行配置。
    返回值描述：返回 tokenizer 和已注入 LoRA 的模型。
    """
    tokenizer = AutoTokenizer.from_pretrained(
        str(config.model_path),
        trust_remote_code=True,
    )
    base_model = AutoModelForSequenceClassification.from_pretrained(
        str(config.model_path),
        trust_remote_code=True,
    )

    # LoRA 关键位置：
    # target_modules 决定在哪些线性层上新增可训练的低秩 A/B 参数。
    # 当前 bge-reranker-v2-m3 是 RoBERTa 风格 encoder，线性层名包含 query/key/value/dense。
    # 第一版选择 query/value，是注意力层 LoRA 的常见低成本起点。
    lora_config = LoraConfig(
        task_type=TaskType.SEQ_CLS, #任务类型：SeqClassification
        r=config.lora_r,
        lora_alpha=config.lora_alpha,
        lora_dropout=config.lora_dropout,
        target_modules=config.target_modules,
        modules_to_save=config.modules_to_save,
    )

    # get_peft_model 会冻结大部分 base_model 参数，并把 LoRA adapter 注入 target_modules。
    # 训练时 optimizer 只会更新 requires_grad=True 的 LoRA 参数和 modules_to_save 中的模块。
    model = get_peft_model(base_model, lora_config)
    model.print_trainable_parameters()
    return tokenizer, model


def save_lora_run_config(path: Path, config: LoraRunConfig) -> None:
    """
    功能描述：保存 LoRA 训练配置，便于复现实验。
    参数描述：path 为输出路径，config 为 LoRA 运行配置。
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
        "loraR": config.lora_r,
        "loraAlpha": config.lora_alpha,
        "loraDropout": config.lora_dropout,
        "targetModules": config.target_modules,
        "modulesToSave": config.modules_to_save,
    }
    path.write_text(
        json.dumps(payload, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )


def run_training(config: LoraRunConfig) -> None:
    """
    功能描述：执行 PEFT LoRA 版 pairwise reranker 微调流程。
    参数描述：config 为 LoRA 运行配置。
    返回值描述：无。
    """
    set_seed(config.random_seed)
    train_records = load_jsonl(config.train_path)
    eval_records = load_jsonl(config.eval_path)
    tokenizer, model = load_lora_model_and_tokenizer(config)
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
    save_lora_run_config(config.output_dir / "lora_run_config.json", config)
    if not config.skip_save_model:
        # PEFT 模型保存时默认保存 adapter 权重和 adapter 配置，不保存完整 base model。
        trainer.save_model(str(config.output_dir))
        tokenizer.save_pretrained(str(config.output_dir))


def main() -> None:
    """
    功能描述：解析命令行参数并启动 LoRA 版 reranker 微调。
    参数描述：无。
    返回值描述：无。
    """
    run_training(parse_args())


if __name__ == "__main__":
    main()
