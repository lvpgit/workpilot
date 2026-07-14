import json
import logging
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from app.config import config
from app.schemas import MultimodalAssetContextItem

logger = logging.getLogger(__name__)


def search_multimodal_assets(
    query: str,
    *,
    conversation_id: str,
    owner_username: str,
    limit: int,
) -> list[MultimodalAssetContextItem]:
    """调用 backend 内部文搜图接口，检索当前用户历史图片、PDF 页面图和视频帧。"""
    normalized_query = query.strip()
    normalized_owner = owner_username.strip()
    if not normalized_query:
        raise ValueError("多模态检索 query 不能为空")
    if not normalized_owner:
        raise ValueError("多模态检索 owner_username 不能为空")

    body = {
        "query": normalized_query,
        "ownerUsername": normalized_owner,
        "conversationId": conversation_id.strip(),
        "limit": max(limit, 1),
    }
    request = Request(
        f"{config.backend_base_url.rstrip('/')}/internal/agent-tools/attachments/image-search",
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={
            "Accept": "application/json",
            "Content-Type": "application/json",
            "X-Internal-Agent-Token": config.agent_tool_internal_token,
        },
        method="POST",
    )

    try:
        with urlopen(request, timeout=config.MULTIMODAL_ASSET_SEARCH_TIMEOUT_SECONDS) as response:
            response_body = response.read().decode("utf-8")
    except HTTPError as error:
        error_body = error.read().decode("utf-8", errors="replace")
        logger.warning("backend 多模态资源检索 HTTP 失败，status=%s，body=%s", error.code, error_body)
        raise RuntimeError(f"backend 多模态资源检索失败，status={error.code}") from error
    except URLError as error:
        logger.warning("backend 多模态资源检索连接失败，reason=%s", error.reason)
        raise RuntimeError(f"backend 多模态资源检索连接失败：{error.reason}") from error
    except TimeoutError as error:
        logger.warning(
            "backend 多模态资源检索超时，timeoutSeconds=%s",
            config.MULTIMODAL_ASSET_SEARCH_TIMEOUT_SECONDS,
        )
        raise RuntimeError("backend 多模态资源检索超时") from error

    payload = json.loads(response_body)
    if not isinstance(payload, dict) or not payload.get("success"):
        message = payload.get("message") if isinstance(payload, dict) else ""
        raise RuntimeError(f"backend 多模态资源检索返回失败：{message}")

    data = payload.get("data", [])
    if not isinstance(data, list):
        return []
    return [_to_context_item(item) for item in data if isinstance(item, dict)]


def _to_context_item(item: dict[str, Any]) -> MultimodalAssetContextItem:
    """将 backend camelCase 图片检索结果转换为 ai-service 内部上下文模型。"""
    return MultimodalAssetContextItem(
        attachment_id=item.get("attachmentId"),
        run_id=item.get("runId"),
        conversation_id=item.get("conversationId"),
        file_name=item.get("fileName"),
        content_type=item.get("contentType"),
        object_key=item.get("objectKey"),
        source=item.get("source"),
        source_type=item.get("sourceType"),
        page_number=item.get("pageNumber"),
        timestamp_seconds=item.get("timestampSeconds"),
        vision_summary=item.get("visionSummary"),
        score=item.get("score"),
    )
