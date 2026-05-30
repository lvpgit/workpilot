from datetime import datetime
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from langchain_core.tools import tool


@tool
def get_current_time(timezone: str = "Asia/Shanghai") -> dict[str, str]:
    """获取指定时区的当前时间。"""
    normalized_timezone = timezone.strip() if timezone else "Asia/Shanghai"
    if not normalized_timezone:
        normalized_timezone = "Asia/Shanghai"

    try:
        current_time = datetime.now(ZoneInfo(normalized_timezone))
    except ZoneInfoNotFoundError as error:
        raise ValueError(f"无效时区：{normalized_timezone}") from error

    return {
        "timezone": normalized_timezone,
        "current_time": current_time.isoformat(),
    }
