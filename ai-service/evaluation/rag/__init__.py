"""独立的 RAG 评测模块，读取样本时不加载 Agent 或模型。"""

from pathlib import Path

# 采集、评分和对照实验共用原有的输出目录，避免移动脚本后读不到历史排名。
OUTPUTS_DIR = Path(__file__).resolve().parent / "outputs"
