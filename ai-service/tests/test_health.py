from unittest import TestCase

from app.observability import build_health_status


class HealthTest(TestCase):
    def test_health_includes_llm_configuration_status(self):
        result = build_health_status()

        self.assertEqual("workpilot-ai-service", result["service"])
        self.assertEqual("UP", result["status"])
        self.assertIn("llmProvider", result)
        self.assertIn("llmModel", result)
        self.assertIn("llmConfigured", result)
        self.assertIn("llmFallbackCount", result)
        self.assertIn("qdrantUrl", result)
        self.assertIn("qdrantCollection", result)
        self.assertIn("ragTopK", result)
        self.assertIn("ragScoreThreshold", result)
        self.assertIn("ragRerankEnabled", result)
        self.assertIn("ragRerankTopN", result)
        self.assertIn("ragRerankScoreThreshold", result)
        self.assertIn("ragQueryRewriteEnabled", result)
        self.assertIn("ragQueryRewriteHistoryLimit", result)
        self.assertIn("checkpointerProvider", result)
        self.assertIn("checkpointerReady", result)
        self.assertIn("checkpointTtlMinutes", result)
        self.assertIn("checkpointRefreshOnRead", result)
        self.assertNotIn("checkpointRedisUrl", result)
        self.assertIsInstance(result["llmConfigured"], bool)
        self.assertIsInstance(result["llmFallbackCount"], int)
        self.assertIsInstance(result["ragTopK"], int)
        self.assertIsInstance(result["ragQueryRewriteEnabled"], bool)
        self.assertIsInstance(result["ragQueryRewriteHistoryLimit"], int)
        self.assertIn(result["checkpointerProvider"], {"memory", "redis"})
        self.assertIsInstance(result["checkpointerReady"], bool)
        self.assertIsInstance(result["checkpointTtlMinutes"], int)
        self.assertIsInstance(result["checkpointRefreshOnRead"], bool)
