import logging
from logging.config import dictConfig

from app.config import config


def configure_logging() -> None:
    """
    配置日志系统，使用dictConfig设置日志格式、处理器和级别。
    """
    dictConfig({
        "version": 1,
        "disable_existing_loggers": False,
        "formatters": {
            "default": {
                "format": "%(asctime)s %(levelname)s %(name)s - %(message)s",
            },
        },
        "handlers": {
            "console": {
                "class": "logging.StreamHandler",
                "formatter": "default",
            },
        },
        "root": {
            "handlers": ["console"],
            "level": config.log_level.upper(),
        },
    })

    logging.getLogger(__name__).info("日志配置初始化完成，级别=%s", config.log_level.upper())
