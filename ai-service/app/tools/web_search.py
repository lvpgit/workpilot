import logging
from typing import Any, Optional

from langchain_core.tools import tool
from langchain_tavily import TavilySearch

from pydantic import BaseModel, Field

from app.config import config
import os

logger = logging.getLogger(__name__)


class WebSearchInput(BaseModel):
    """web_search 工具的入参定义，供 LLM 生成结构化联网搜索参数。"""

    query: str = Field(
        description=(
            "联网搜索关键词。仅用于外部互联网信息、最新信息、新闻、公开资料或不在内部知识库中的问题；"
            "不要用于查询 WorkPilot 内部工单，也不要替代知识库制度内容问答。"
        ),
    )
    max_results: Optional[int] = Field(
        default=None,
        ge=1,
        description="返回搜索结果数量，默认使用系统配置，超过 10 时会自动按 10 查询。",
    )


@tool("web_search", args_schema=WebSearchInput)
def web_search(query: str, max_results: Optional[int] = None) -> dict:
    """使用 Tavily 搜索外部互联网信息，返回结构化搜索结果。"""
    normalized_query = query.strip() if query else ""
    if not normalized_query:
        return _empty_result(query="", error="联网搜索关键词不能为空")
    if not config.WEB_SEARCH_ENABLED:
        return _empty_result(query=normalized_query, error="联网搜索未启用")
    if config.WEB_SEARCH_PROVIDER.strip().upper() != "TAVILY":
        return _empty_result(
            query=normalized_query,
            error=f"暂不支持的联网搜索 provider：{config.WEB_SEARCH_PROVIDER}",
        )
    if not config.TAVILY_API_KEY:
        return _empty_result(query=normalized_query, error="联网搜索未配置 TAVILY_API_KEY")

    if not os.environ.get("TAVILY_API_KEY"):
        os.environ["TAVILY_API_KEY"] = config.TAVILY_API_KEY
    try:
        tavily = TavilySearch(
            max_results=_normalize_max_results(max_results))
        
        tavily_results = tavily.invoke({"query":normalized_query})
        results = _normalize_results(tavily_results)
        if not results:
            return _empty_result(query=normalized_query, error="联网搜索未返回结果，请尝试换一个更具体的搜索词")

        logger.info("联网搜索工具调用成功，query=%s，resultCount=%s", normalized_query, len(results))
        return {
            "query": normalized_query,
            "provider": "tavily",
            "results": results,
            "count": len(results),
        }
    except Exception as error:
        logger.exception("联网搜索工具调用失败，异常类型=%s", type(error).__name__)
        return _empty_result(query=normalized_query, error=str(error))


def _normalize_max_results(max_results: Optional[int]) -> int:
    """归一化联网搜索结果数量，避免单次工具调用返回过多外部内容。"""
    configured_limit = config.WEB_SEARCH_MAX_RESULTS or 5
    requested_limit = max_results or configured_limit
    return max(1, min(requested_limit, 10))


def _normalize_results(payload: Any) -> list[dict]:
    """将 Tavily 返回结果归一化为列表结构，方便 LLM 和前端引用。"""
    if isinstance(payload, dict):
        raw_results = payload.get("results", [])
    elif isinstance(payload, list):
        raw_results = payload
    else:
        raw_results = []

    results: list[dict] = []
    for item in raw_results:
        if not isinstance(item, dict):
            continue
        results.append({
            "title": item.get("title", ""),
            "url": item.get("url", ""),
            "content": item.get("content", ""),
            "score": item.get("score"),
            "published_date": item.get("published_date"),
        })
    return results


def _empty_result(query: str, error: str) -> dict:
    """构造联网搜索失败或未启用时的结构化空结果。"""
    return {
        "query": query,
        "provider": "tavily",
        "results": [],
        "count": 0,
        "error": error,
    }
