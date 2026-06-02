from pathlib import Path
from unittest import TestCase

from app.config import AI_SERVICE_ROOT, Config


class ConfigTest(TestCase):
    def test_config_loads_ai_service_env_file(self):
        self.assertEqual(
            AI_SERVICE_ROOT / ".env",
            Path(Config.model_config["env_file"]),
        )

    def test_config_defaults_to_memory_without_env_file(self):
        self.assertEqual("memory", Config(_env_file=None).checkpointer_provider)
