import logging
from unittest import TestCase

from app.logging_config import configure_logging


class LoggingConfigTest(TestCase):
    def test_configure_logging_enables_info_logs(self):
        configure_logging()

        self.assertTrue(logging.getLogger().isEnabledFor(logging.INFO))
