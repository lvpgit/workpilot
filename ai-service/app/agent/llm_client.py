from functools import lru_cache
import logging
from time import perf_counter

from langchain.chat_models import init_chat_model

from app.config import config
from app.schemas import KnowledgeContextItem

logger = logging.getLogger(__name__)

SYSTEM_PROMPT = """你是企业内部知识库助手。
请优先根据提供的知识片段回答用户问题，并遵循以下规则：
1. 只使用知识片段中明确存在的信息，不要编造原因、步骤或结论。
2. 如果知识片段不足以回答问题，明确说明当前知识库信息不足。
3. 回答应简洁、清晰，并优先给出可执行的处理建议。
4. 不要生成引用链接或引用编号，引用来源由系统单独处理。
"""


@lru_cache(maxsize=1)  # 缓存LLM模型实例，避免重复初始化
def get_llm_model():
    """初始化并返回LLM模型实例，使用lru_cache确保只创建一次。"""
    print("初始化LLM模型...")
    return init_chat_model(
        model_provider=config.llm_provider,
        model=config.llm_model,
        api_key=config.openai_api_key,
        base_url=config.openai_base_url,
    )


def answer(message: str, knowledge_context: list[KnowledgeContextItem]) -> str:
    normalized_message = message.strip()
    if not normalized_message:
        raise ValueError("用户问题不能为空")

    started_at = perf_counter()
    try:
        response = get_llm_model().invoke([
            {"role": "system", "content": SYSTEM_PROMPT},
            {
                "role": "user",
                "content": build_user_prompt(normalized_message, knowledge_context),
            },
        ])
    except Exception as error:
        elapsed_ms = round((perf_counter() - started_at) * 1000)
        logger.warning(
            "LLM 调用失败，provider=%s，model=%s，知识片段数=%s，耗时=%s ms，异常类型=%s",
            config.llm_provider,
            config.llm_model,
            len(knowledge_context),
            elapsed_ms,
            type(error).__name__,
        )
        raise

    elapsed_ms = round((perf_counter() - started_at) * 1000)
    logger.info(
        "LLM 调用成功，provider=%s，model=%s，知识片段数=%s，耗时=%s ms",
        config.llm_provider,
        config.llm_model,
        len(knowledge_context),
        elapsed_ms,
    )

    content = response.content
    if not isinstance(content, str) or not content.strip():
        raise RuntimeError("LLM 返回内容为空")
    return content.strip()


def build_user_prompt(message: str, knowledge_context: list[KnowledgeContextItem]) -> str:
    context_text = build_context_text(knowledge_context)
    return f"""用户问题：
{message}

知识片段：
{context_text}

请基于以上知识片段回答用户问题。"""


def build_context_text(knowledge_context: list[KnowledgeContextItem]) -> str:
    if not knowledge_context:
        return "未检索到相关知识片段。"

    return "\n\n".join(
        format_context_item(index, item)
        for index, item in enumerate(knowledge_context, start=1)
    )


def format_context_item(index: int, item: KnowledgeContextItem) -> str:
    return "\n".join([
        f"[来源 {index}]",
        f"文档：{item.document_title or '未知文档'}",
        f"文件：{item.file_name or '未知文件'}",
        f"片段：{item.chunk_index if item.chunk_index is not None else '未知'}",
        f"内容：{item.content.strip()}",
    ])


if __name__ == "__main__":
    res = get_llm_model().invoke([{"role": "user", "content": "你是谁?"}])
    print(res)
