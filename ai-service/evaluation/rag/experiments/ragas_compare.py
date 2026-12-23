"""用 Ragas 复评已保存的文本 RAG 回答，不重新路由、检索或生成回答。"""

import argparse
import asyncio
import json
import math
import os
import re
from hashlib import sha256
from importlib.metadata import version
from pathlib import Path

from app.config import config
from evaluation import DATASETS_DIR
from evaluation.rag import OUTPUTS_DIR
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.core.evidence_mapper import build_qrels
from evaluation.rag.e2e.runner import save_json
from evaluation.rag.retrieval.metrics import precision_at_k

SOURCE = OUTPUTS_DIR / "e2e" / "dev-workpilot"
SELECTION = DATASETS_DIR / "dev-ragas.json"
# 每项记录对应的本地指标和 Ragas 入参。忠实度不看标准答案，相关性也不看检索片段。
METRICS = {
    "ContextPrecision": ("precision", ("user_input", "retrieved_contexts", "reference")),
    "ContextRecall": ("coverage", ("user_input", "retrieved_contexts", "reference")),
    "Faithfulness": ("faithfulness", ("user_input", "response", "retrieved_contexts")),
    "AnswerRelevancy": ("relevant", ("user_input", "response")),
}


def extract_contexts(record: dict, question: str) -> list[str]:
    """从历史记录中还原模型实际看到的各条来源，保持原排名，不混入问题和视觉提示。"""
    message = record["messages"][-1]
    prefix = f"用户问题：\n{question}\n\n知识片段：\n"
    content, marker, _ = message["content"].rpartition("\n\n历史视觉资源：\n")
    if message["role"] != "user" or not marker or not content.startswith(prefix):
        raise ValueError(f"{record['caseId']} 的提问或提示词格式与评测输入不符")
    # 旧记录只存了拼接后的提示词。按来源编号还原段落，不能按空行拆分片段正文。
    parts = re.split(r"(?m)^\[来源 (\d+)\]\n", content[len(prefix):])
    ids = record["chunkIds"]
    if not ids or parts[0] or parts[1::2] != [str(i + 1) for i in range(len(ids))]:
        raise ValueError(f"{record['caseId']} 的来源编号与片段数量不符")
    return [part.strip() for part in parts[2::2]]


def load_samples(source: Path, selection: dict[str, str]) -> tuple[dict, list[dict]]:
    """核对题集、报告和单题记录，返回原评测配置、六题的 Ragas 输入及本地对照分数。"""
    dataset = load_dataset(DATASETS_DIR / "dev-workpilot.json")
    batch = json.loads((source / "batch.json").read_bytes())
    report = json.loads((source / "report.json").read_bytes())
    settings = report["settings"]
    dataset_hash = sha256(dataset.model_dump_json().encode()).hexdigest()
    if settings != batch["settings"] or settings["datasetHash"] != dataset_hash:
        raise ValueError("题集与端到端评测批次不匹配，不能混用参考答案")
    qrels, _ = build_qrels(dataset, batch["matches"])
    cases = {case.id: (i, case) for i, case in enumerate(dataset.cases, 1)}
    results = {row["caseId"]: row for row in report["results"]}
    samples = []
    for key, purpose in selection.items():
        number, case = cases[key]
        row = json.loads((source / "cases" / f"{number:03}.json").read_bytes())
        result = results[key]
        if case.input.history or case.gold.expected_action != "answer":
            raise ValueError(f"{key} 不是有标准答案的单轮问题")
        if not row["completed"] or row["caseId"] != key or result["error"]:
            raise ValueError(f"{key} 缺少完整的端到端结果")
        record = row["record"]
        ranking = result["trace"]["finalRanking"]
        if (record["caseId"] != key or result["question"] != case.input.question
                or record["answer"] != result["answer"] or record["chunkIds"] != ranking):
            raise ValueError(f"{key} 的回答或排名与报告不一致")
        contexts = extract_contexts(record, case.input.question)
        samples.append({
            "caseId": key, "purpose": purpose,
            "inputs": {
                "user_input": case.input.question, "response": record["answer"],
                "reference": case.gold.reference_answer,
                "retrieved_contexts": contexts,
            },
            "workpilot": {
                "precision": precision_at_k(qrels[key], ranking, len(ranking)),
                "coverage": result["finalCoverage"], "faithfulness": result["scores"]["faithfulness"],
                "relevant": result["scores"]["answerRelevancy"],
            },
        })
    return settings, samples


def build_metrics(chat_client, embedding_client, models: dict) -> dict:
    """用两个 OpenAI 兼容客户端构造官方指标，沿用原批次的忠实度和切题裁判。"""
    os.environ["RAGAS_DO_NOT_TRACK"] = "true"
    from ragas.embeddings.base import embedding_factory
    from ragas.llms import llm_factory
    from ragas.metrics.collections import AnswerRelevancy, ContextPrecision, ContextRecall, Faithfulness

    judge = llm_factory(models["judge"], client=chat_client)
    relevance = llm_factory(models["relevancy"], client=chat_client)
    embeddings = embedding_factory("openai", model=models["embedding"], client=embedding_client)
    return {
        "ContextPrecision": ContextPrecision(llm=judge),
        "ContextRecall": ContextRecall(llm=judge),
        "Faithfulness": Faithfulness(llm=judge),
        "AnswerRelevancy": AnswerRelevancy(llm=relevance, embeddings=embeddings),
    }


def format_score(value: float | None) -> str:
    """保留三位小数，空分数不按零分展示。"""
    return "-" if value is None else f"{value:.3f}"


def render_report(report: dict) -> str:
    """按题并列两套得分，说明口径区别并标明未完成项。"""
    lines = [
        "# Ragas 小样本对照", "",
        "每格为 **WorkPilot / Ragas**。按原题复评，分数含义不同，不计算两者的分差。",
        "横线表示该指标没有有效分数，失败的请求会在下次运行时补评。", "",
        "| 题号 | 片段精度 / ContextPrecision | 证据覆盖 / ContextRecall | 忠实度 / Faithfulness | 切题 / AnswerRelevancy |",
        "| --- | ---: | ---: | ---: | ---: |",
    ]
    for row in report["results"]:
        cells = []
        for metric, (local, _) in METRICS.items():
            score = "失败" if metric in row["errors"] else format_score(row["ragas"].get(metric))
            cells.append(f"{format_score(row['workpilot'][local])} / {score}")
        lines.append(f"| {row['caseId']} | " + " | ".join(cells) + " |")
    lines.extend([
        "", "- 片段精度按返回的片段 ID 计算；Ragas 根据参考答案判断每个片段是否有用，并考虑排名。",
        "- 证据覆盖按标注要点匹配片段 ID；Ragas 核对参考答案中的陈述能否从片段推出。",
        "- 忠实度都核验回答的事实依据，但拆分和判断方式不同。切题是二分类，Ragas 用反向生成问题和向量相似度。",
        "", "## 复核线索", "",
    ])
    for row in report["results"]:
        lines.append(f"- {row['caseId']}：{row['purpose']}")
    return "\n".join(lines) + "\n"


async def score_samples(report: dict, metrics: dict, output: Path) -> None:
    """逐项调用 Ragas，立即保存有效判断；续跑跳过已评分项，失败只记录异常类型。"""
    for row in report["results"]:
        for name, (_, fields) in METRICS.items():
            if name in row["ragas"]:
                continue
            try:
                result = await metrics[name].ascore(**{key: row["inputs"][key] for key in fields})
                value = float(result.value)
                # 没有可核验陈述时 Ragas 可返回 NaN；JSON 用 null 表示不适用。
                row["ragas"][name] = value if math.isfinite(value) else None
                row["errors"].pop(name, None)
            except Exception as exc:
                row["errors"][name] = type(exc).__name__
            save_json(output / "report.json", report)
            label = row["errors"].get(name) or format_score(row["ragas"].get(name))
            print(f"{row['caseId']} / {name}：{label}", flush=True)


async def run(output: Path, preview: bool) -> int:
    """准备固定批次，按需调用裁判和向量模型，生成对照表并返回未完成的指标数。"""
    settings, samples = load_samples(SOURCE, json.loads(SELECTION.read_bytes()))
    models = {"judge": settings["judge"], "relevancy": settings["config"]["llm_model"],
              "embedding": config.embedding_model}
    print(f"裁判：{models['judge']}，切题：{models['relevancy']}，向量：{models['embedding']}")
    for item in samples:
        print(f"{item['caseId']}：{len(item['inputs']['retrieved_contexts'])} 条片段，{item['purpose']}")
    if preview:
        return 0

    # 复用时同时检查输入、原有评分和模型，避免将不同批次拼成一张表。
    batch = {"models": models, "ragasVersion": version("ragas"),
             "sampleHash": sha256(json.dumps(samples, sort_keys=True).encode()).hexdigest()}
    path = output / "report.json"
    if path.exists():
        report = json.loads(path.read_bytes())
        if report["batch"] != batch:
            raise ValueError("已有结果来自其他批次，请用 --output-dir 指定新目录")
    else:
        output.mkdir(parents=True, exist_ok=True)
        report = {"batch": batch, "results": [dict(s, ragas={}, errors={}) for s in samples]}

    if any(METRICS.keys() - r["ragas"].keys() for r in report["results"]):
        from openai import AsyncOpenAI

        if config.llm_provider != "openai" or config.embedding_provider != "openai":
            raise ValueError("本实验需要 OpenAI 兼容的聊天和向量模型配置")
        async with (
            AsyncOpenAI(api_key=config.openai_api_key, base_url=config.openai_base_url) as chat,
            AsyncOpenAI(api_key=config.openai_api_key, base_url=config.embedding_base_url) as embeddings,
        ):
            await score_samples(report, build_metrics(chat, embeddings, models), output)
    (output / "report.md").write_text(render_report(report), encoding="utf-8")
    print(f"对照报告：{output / 'report.md'}")
    return sum(len(r["errors"]) for r in report["results"])


def main() -> None:
    """解析实验参数，支持无模型预览及失败续跑，不修改原始评测文件。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preview", action="store_true", help="只校验已保存的材料，不调用模型")
    parser.add_argument("--output-dir", type=Path, default=OUTPUTS_DIR / "experiments" / "ragas")
    args = parser.parse_args()
    try:
        failures = asyncio.run(run(args.output_dir, args.preview))
    except ImportError:
        parser.error("请使用评测环境，并安装 evaluation/requirements-ragas.txt")
    except (OSError, KeyError, ValueError) as exc:
        parser.error(str(exc))
    if failures:
        raise SystemExit(f"有 {failures} 项失败，重新执行原命令只补失败项")


if __name__ == "__main__":
    main()
