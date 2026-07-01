import base64
import logging
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from app.config import config

logger = logging.getLogger(__name__)


def fetch_attachment_bytes(object_key: str, content_type: str | None = None) -> bytes:
    """通过 backend 内部接口下载聊天附件原始字节。"""
    normalized_object_key = (object_key or "").strip()
    if not normalized_object_key:
        raise ValueError("附件 objectKey 不能为空")

    params: dict[str, str] = {"objectKey": normalized_object_key}
    if content_type and content_type.strip():
        params["contentType"] = content_type.strip()
    base_url = config.backend_base_url.rstrip("/")
    url = f"{base_url}/internal/agent-tools/attachments/content?{urlencode(params)}"
    request = Request(
        url,
        headers={
            "Accept": "application/octet-stream",
            "X-Internal-Agent-Token": config.agent_tool_internal_token,
        },
        method="GET",
    )

    try:
        with urlopen(request, timeout=config.backend_request_timeout_seconds) as response:
            return response.read()
    except HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        logger.warning("backend 附件下载 HTTP 失败，status=%s，body=%s", error.code, body)
        raise RuntimeError(f"backend 附件下载失败，status={error.code}") from error
    except URLError as error:
        logger.warning("backend 附件下载连接失败，reason=%s", error.reason)
        raise RuntimeError(f"backend 附件下载连接失败：{error.reason}") from error


def build_data_url(content: bytes, content_type: str) -> str:
    """将附件字节转成可作为 image_url 使用的 data URL。"""
    normalized_content_type = (content_type or "application/octet-stream").strip() or "application/octet-stream"
    encoded = base64.b64encode(content).decode("ascii")
    return f"data:{normalized_content_type};base64,{encoded}"


def fetch_attachment_data_url(object_key: str, content_type: str) -> str:
    """下载附件内容并转换为 data URL，主要用于本地多模态图片输入。"""
    return build_data_url(fetch_attachment_bytes(object_key, content_type), content_type)