"""准备两组知识片段，分别采集模型回答，并根据逐条评阅结果计算生成指标。"""

from pathlib import Path

from evaluation.rag import OUTPUTS_DIR

# 分步命令默认使用三题样例；一键入口 pipeline 默认使用完整开发集。
GENERATION_DIR = OUTPUTS_DIR / "generation"
SAMPLE_DIR = GENERATION_DIR / "sample"
SAMPLE_ANSWERS = SAMPLE_DIR / "three-cases-answers.json"
CALIBRATION_DIR = GENERATION_DIR / "calibration"
# 小样本校准与完整复评共用同一裁判，普通评测仍沿用原模型配置。
DEFAULT_JUDGE_MODEL = "deepseek-v4.1-flash-1017"


def latest_file(answers: Path, name: str) -> Path:
    """在该批回答的各轮补评中找指定文件，返回最新可用版本，未补评时返回原路径。"""
    folder = answers.parent / (answers.stem.removesuffix("-answers") + "-retries")
    candidates = (p / name for p in folder.iterdir() if p.name.isdigit()) if folder.is_dir() else ()
    return max((p for p in candidates if p.is_file()), key=lambda p: int(p.parent.name), default=answers.with_name(name))


def faithfulness_path(answers: Path, version: str) -> Path:
    """按回答文件和裁判版本推导忠实度报告路径，供评阅和汇总共用。"""
    prefix = answers.stem.removesuffix("-answers")
    suffix = "" if version == "v1" else f"-{version}"
    # 三题样例的 V3 已有重试前后两份报告，正式评分使用重试后的版本。
    if version == "v3" and answers.resolve() == SAMPLE_ANSWERS.resolve():
        suffix += "-retry"
    return answers.with_name(f"{prefix}-faithfulness{suffix}.json")
