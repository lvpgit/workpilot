"""用同一组预标样本比较新旧裁判，分别报告要点判断、陈述提取和依据核验结果。"""

import argparse
import json
import re
from pathlib import Path

from app.agent.llm_client import get_llm_model
from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag.core.dataset import DatasetModel, load_dataset
from evaluation.rag.experiments import fact_judge, faithfulness_judge
from evaluation.rag.generation import CALIBRATION_DIR, DEFAULT_JUDGE_MODEL
from evaluation.rag.generation.faithfulness import Extraction, verification_schema
from evaluation.rag.generation.judge import FactJudgment

SAMPLES = DATASETS_DIR / "dev-judge-regression.json"
VERSIONS = (("v2", "v3"), ("v3", "v4"))


class RegressionSet(DatasetModel):
    """把两类独立样本放在同一份文件中，预期标签只用于本地比较。"""

    facts: list[fact_judge.Sample]
    faithfulness: list[faithfulness_judge.Sample]


def main(argv: list[str] | None = None) -> None:
    """根据命令行参数预检样本或调用两版裁判，在独立目录保存两组对照结果。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preview", action="store_true", help="只校验样本并估算调用量")
    parser.add_argument("--model", default=DEFAULT_JUDGE_MODEL, help="仅本次校准使用的裁判模型，默认 %(default)s")
    parser.add_argument("--output-dir", type=Path, help="另存结果，默认按裁判模型分目录")
    args = parser.parse_args(argv)
    model_name = args.model.strip()
    if not model_name:
        parser.error("裁判模型名不能为空")
    # 只清理目录名，发给兼容网关的模型标识保留版本号和可能的供应商前缀。
    slug = re.sub(r"[^A-Za-z0-9_.-]+", "-", model_name)
    output = args.output_dir or CALIBRATION_DIR / f"regression-{slug}"
    dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
    samples = RegressionSet.model_validate_json(SAMPLES.read_bytes())
    faithfulness_judge.validate_samples(samples.faithfulness)
    for version, _ in VERSIONS:
        fact_judge.validate_samples(dataset, samples.facts, version)
    # 前后两版要对照相同的要求，不能将评分标准变化算成裁判进步。
    ids = {sample.case_id for sample in samples.facts}
    for case in dataset.cases:
        if case.id in ids and any(p.answer_criterion or p.supplementary for p in case.gold.required_facts):
            parser.error(f"新旧版评分要求不同，不能共用校准标签：{case.id}")
    calls = len(VERSIONS) * (len(samples.facts) + 2 * len(samples.faithfulness))
    print(f"裁判模型：{model_name}，结果目录：{output}")
    print(f"要点样本 {len(samples.facts)} 份，忠实度样本 {len(samples.faithfulness)} 份，两版预计调用 {calls} 次")
    if args.preview:
        return
    if output.exists():
        parser.error(f"请用 --output-dir 选择新目录：{output}")
    model = get_llm_model(model=model_name)
    output.mkdir(parents=True)
    failed = False
    for facts, faith in VERSIONS:
        # 先独立判断要点，再用固定陈述测试核验，避免提取偏差影响核验指标。
        fact_result = fact_judge.calibrate(
            dataset, samples.facts, model.with_structured_output(FactJudgment).invoke, version=facts,
        )
        faith_result = faithfulness_judge.calibrate(
            samples.faithfulness, model.with_structured_output(Extraction).invoke,
            model.with_structured_output(verification_schema(faith)).invoke, version=faith,
        )
        result = {
            "samples": SAMPLES.name, "judgeModel": model_name, "judgeProvider": config.llm_provider,
            "factsVersion": facts, "faithfulnessVersion": faith, "facts": fact_result, "faithfulness": faith_result,
        }
        path = output / f"facts-{facts}-faithfulness-{faith}.json"
        with path.open("x", encoding="utf-8") as file:
            json.dump(result, file, ensure_ascii=False, indent=2)
        print(f"要点 {facts}、忠实度 {faith}：{path}")
        for label, stats in (("要点", fact_result), ("提取", faith_result["extraction"]),
                             ("核验", faith_result["verification"])):
            matched = stats["aligned"] if label == "提取" else stats["matched"]
            print(f"  {label}：有效 {stats['evaluated']}/{stats['total']}，其中一致 {matched} 项")
            failed |= stats["evaluated"] != stats["total"]
    if failed:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
