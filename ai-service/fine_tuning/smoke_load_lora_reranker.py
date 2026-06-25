import argparse
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import torch
from peft import PeftModel
from transformers import AutoModelForSequenceClassification, AutoTokenizer


DEFAULT_BASE_MODEL_PATH = Path("D:/models/bge-reranker-v2-m3")
DEFAULT_ADAPTER_PATH = Path("fine_tuning/outputs/smoke-test-lora-reranker-save")
DEFAULT_QUERY = "员工连续输错五次密码后，账号会锁定多久？"
DEFAULT_PASSAGE = "普通密码错误导致的账号锁定会在三十分钟后自动解除。"


@dataclass(frozen=True)
class SmokeConfig:
    """功能描述：保存 LoRA adapter 加载与打分烟测配置。"""

    base_model_path: Path
    adapter_path: Path
    query: str
    passage: str
    max_length: int
    device: str | None
    compare_base: bool
    merge_and_score: bool


def parse_args() -> SmokeConfig:
    """
    功能描述：解析 LoRA adapter 加载烟测命令行参数。
    参数描述：无。
    返回值描述：返回 SmokeConfig。
    """
    parser = argparse.ArgumentParser(
        description="Smoke test loading a PEFT LoRA reranker adapter and scoring one query-passage pair.",
    )
    parser.add_argument("--base-model-path", type=Path, default=DEFAULT_BASE_MODEL_PATH)
    parser.add_argument("--adapter-path", type=Path, default=DEFAULT_ADAPTER_PATH)
    parser.add_argument("--query", type=str, default=DEFAULT_QUERY)
    parser.add_argument("--passage", type=str, default=DEFAULT_PASSAGE)
    parser.add_argument("--max-length", type=int, default=512)
    parser.add_argument("--device", type=str, default=None)
    parser.add_argument(
        "--no-compare-base",
        action="store_true",
        help="Skip scoring with the base model before loading the LoRA adapter.",
    )
    parser.add_argument(
        "--merge-and-score",
        action="store_true",
        help="Also merge the adapter into the base model and score once after merging.",
    )
    args = parser.parse_args()
    if args.max_length <= 0:
        raise ValueError("--max-length 必须大于 0")
    return SmokeConfig(
        base_model_path=args.base_model_path,
        adapter_path=args.adapter_path,
        query=args.query,
        passage=args.passage,
        max_length=args.max_length,
        device=args.device,
        compare_base=not args.no_compare_base,
        merge_and_score=args.merge_and_score,
    )


def resolve_device(device: str | None) -> torch.device:
    """
    功能描述：选择推理设备，优先使用用户指定设备，其次自动选择 CUDA 或 CPU。
    参数描述：device 为可选设备名称。
    返回值描述：返回 torch.device 对象。
    """
    if device:
        return torch.device(device)
    return torch.device("cuda" if torch.cuda.is_available() else "cpu")


def load_base_model_and_tokenizer(config: SmokeConfig):
    """
    功能描述：加载基础 reranker 模型和 tokenizer。
    参数描述：config 为烟测配置。
    返回值描述：返回 tokenizer 和基础 sequence classification 模型。
    """
    tokenizer = AutoTokenizer.from_pretrained(
        str(config.base_model_path),
        trust_remote_code=True,
    )
    model = AutoModelForSequenceClassification.from_pretrained(
        str(config.base_model_path),
        trust_remote_code=True,
    )
    return tokenizer, model


def load_lora_adapter(base_model, adapter_path: Path):
    """
    功能描述：把 LoRA adapter 加载到基础模型上，得到 PEFT 模型。
    参数描述：base_model 为基础 reranker，adapter_path 为 adapter 输出目录。
    返回值描述：返回组合后的 PeftModel。
    """
    # LoRA 推理关键位置：
    # adapter_path 不是完整模型，它只保存 LoRA A/B 参数和 adapter 配置。
    # PeftModel.from_pretrained 会读取 adapter_config.json，并把 adapter 权重挂到 base_model 上。
    return PeftModel.from_pretrained(
        base_model,
        str(adapter_path),
    )


def score_pair(
    model,
    tokenizer,
    *,
    query: str,
    passage: str,
    max_length: int,
    device: torch.device,
) -> dict[str, float]:
    """
    功能描述：使用 reranker 对一个 query-passage 句对打分。
    参数描述：model/tokenizer 为模型组件，query/passage 为待评分文本，max_length 为最大长度，device 为推理设备。
    返回值描述：返回原始 logit 分数和 sigmoid 后分数。
    """
    model.to(device)
    model.eval()
    encoded = tokenizer(
        query,
        passage,
        padding=True,
        truncation=True,
        max_length=max_length,
        return_tensors="pt",
    )
    encoded = {
        name: tensor.to(device)
        for name, tensor in encoded.items()
    }
    with torch.no_grad():
        outputs = model(**encoded)
        score = extract_score(outputs.logits)
        probability_like_score = torch.sigmoid(score)
    return {
        "rawScore": float(score.detach().cpu()),
        "sigmoidScore": float(probability_like_score.detach().cpu()),
    }


def extract_score(logits: torch.Tensor) -> torch.Tensor:
    """
    功能描述：从 sequence classification logits 中抽取 reranker 的一维分数。
    参数描述：logits 为模型输出的原始 logits。
    返回值描述：返回标量分数张量。
    """
    if logits.ndim == 2 and logits.shape[-1] == 1:
        return logits.squeeze(-1)[0]
    if logits.ndim == 2 and logits.shape[-1] > 1:
        return logits[:, -1][0]
    return logits.reshape(-1)[0]


def read_adapter_config(adapter_path: Path) -> dict[str, Any]:
    """
    功能描述：读取 adapter_config.json，展示 adapter 与 base model 的关系。
    参数描述：adapter_path 为 adapter 输出目录。
    返回值描述：返回 adapter 配置字典；文件不存在时返回空字典。
    """
    config_path = adapter_path / "adapter_config.json"
    if not config_path.exists():
        return {}
    return json.loads(config_path.read_text(encoding="utf-8"))


def run_smoke(config: SmokeConfig) -> dict[str, Any]:
    """
    功能描述：执行 base model、LoRA adapter 和可选 merge 后模型的打分烟测。
    参数描述：config 为烟测配置。
    返回值描述：返回包含输入、adapter 配置摘要和打分结果的字典。
    """
    device = resolve_device(config.device)
    adapter_config = read_adapter_config(config.adapter_path)
    result: dict[str, Any] = {
        "baseModelPath": str(config.base_model_path),
        "adapterPath": str(config.adapter_path),
        "device": str(device),
        "query": config.query,
        "passage": config.passage,
        "adapterConfig": {
            "peftType": adapter_config.get("peft_type"),
            "taskType": adapter_config.get("task_type"),
            "targetModules": adapter_config.get("target_modules"),
            "r": adapter_config.get("r"),
            "loraAlpha": adapter_config.get("lora_alpha"),
            "loraDropout": adapter_config.get("lora_dropout"),
            "baseModelNameOrPath": adapter_config.get("base_model_name_or_path"),
        },
        "scores": {},
    }

    if config.compare_base:
        tokenizer, base_model = load_base_model_and_tokenizer(config)
        result["scores"]["base"] = score_pair(
            base_model,
            tokenizer,
            query=config.query,
            passage=config.passage,
            max_length=config.max_length,
            device=device,
        )
        del base_model
        if device.type == "cuda":
            torch.cuda.empty_cache()

    tokenizer, base_model = load_base_model_and_tokenizer(config)
    lora_model = load_lora_adapter(base_model, config.adapter_path)
    result["scores"]["basePlusAdapter"] = score_pair(
        lora_model,
        tokenizer,
        query=config.query,
        passage=config.passage,
        max_length=config.max_length,
        device=device,
    )

    if config.merge_and_score:
        # merge_and_unload 会把 LoRA 增量合并回 base model 权重，返回普通 Transformers 模型。
        # 合并适合部署简化，但会失去“一个 base model 切换多个 adapter”的灵活性。
        merged_model = lora_model.merge_and_unload()
        result["scores"]["merged"] = score_pair(
            merged_model,
            tokenizer,
            query=config.query,
            passage=config.passage,
            max_length=config.max_length,
            device=device,
        )

    return result


def main() -> None:
    """
    功能描述：执行 LoRA adapter 加载烟测并打印 JSON 结果。
    参数描述：无。
    返回值描述：无。
    """
    result = run_smoke(parse_args())
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
