from unittest import TestCase
from unittest.mock import Mock, patch

from app.agent.tool_executor import list_tools
from app.config import config
from app.tools.web_search import web_search


class WebSearchToolTest(TestCase):
    def test_web_search_calls_tavily_and_returns_structured_results(self):
        tavily = Mock()
        tavily.invoke.return_value = {
            "results": [
                {
                    "title": "OpenAI news",
                    "url": "https://example.com/openai",
                    "content": "OpenAI released an update.",
                    "score": 0.92,
                    "published_date": "2026-06-07",
                    "ignored": "not exposed",
                }
            ]
        }

        with (
            patch.object(config, "WEB_SEARCH_ENABLED", True),
            patch.object(config, "WEB_SEARCH_PROVIDER", "TAVILY"),
            patch.object(config, "WEB_SEARCH_MAX_RESULTS", 5),
            patch.object(config, "TAVILY_API_KEY", "test-key"),
            patch("app.tools.web_search.TavilySearch", return_value=tavily) as tavily_search,
        ):
            result = web_search.invoke({"query": " OpenAI latest ", "max_results": 20})

        tavily_search.assert_called_once()
        self.assertEqual(10, tavily_search.call_args.kwargs["max_results"])
        tavily.invoke.assert_called_once_with({"query": "OpenAI latest"})
        self.assertEqual("OpenAI latest", result["query"])
        self.assertEqual("tavily", result["provider"])
        self.assertEqual(1, result["count"])
        self.assertEqual("OpenAI news", result["results"][0]["title"])
        self.assertEqual("https://example.com/openai", result["results"][0]["url"])
        self.assertNotIn("ignored", result["results"][0])

    def test_web_search_returns_structured_error_when_disabled(self):
        with patch.object(config, "WEB_SEARCH_ENABLED", False):
            result = web_search.invoke({"query": "OpenAI latest"})

        self.assertEqual([], result["results"])
        self.assertEqual(0, result["count"])
        self.assertEqual("联网搜索未启用", result["error"])

    def test_web_search_returns_structured_error_when_provider_is_unsupported(self):
        with (
            patch.object(config, "WEB_SEARCH_ENABLED", True),
            patch.object(config, "WEB_SEARCH_PROVIDER", "BRAVE"),
        ):
            result = web_search.invoke({"query": "OpenAI latest"})

        self.assertEqual([], result["results"])
        self.assertEqual(0, result["count"])
        self.assertIn("暂不支持的联网搜索 provider", result["error"])

    def test_web_search_returns_structured_error_without_api_key(self):
        with (
            patch.object(config, "WEB_SEARCH_ENABLED", True),
            patch.object(config, "WEB_SEARCH_PROVIDER", "TAVILY"),
            patch.object(config, "TAVILY_API_KEY", ""),
        ):
            result = web_search.invoke({"query": "OpenAI latest"})

        self.assertEqual([], result["results"])
        self.assertEqual(0, result["count"])
        self.assertEqual("联网搜索未配置 TAVILY_API_KEY", result["error"])

    def test_web_search_returns_structured_error_when_tavily_returns_no_results(self):
        tavily = Mock()
        tavily.invoke.return_value = {"results": []}

        with (
            patch.object(config, "WEB_SEARCH_ENABLED", True),
            patch.object(config, "WEB_SEARCH_PROVIDER", "TAVILY"),
            patch.object(config, "TAVILY_API_KEY", "test-key"),
            patch("app.tools.web_search.TavilySearch", return_value=tavily),
        ):
            result = web_search.invoke({"query": "very specific no result query"})

        self.assertEqual([], result["results"])
        self.assertEqual(0, result["count"])
        self.assertIn("联网搜索未返回结果", result["error"])

    def test_web_search_returns_structured_error_when_tavily_fails(self):
        with (
            patch.object(config, "WEB_SEARCH_ENABLED", True),
            patch.object(config, "WEB_SEARCH_PROVIDER", "TAVILY"),
            patch.object(config, "TAVILY_API_KEY", "test-key"),
            patch("app.tools.web_search.TavilySearch", side_effect=RuntimeError("search failed")),
            patch("app.tools.web_search.logger.exception"),
        ):
            result = web_search.invoke({"query": "OpenAI latest"})

        self.assertEqual([], result["results"])
        self.assertEqual(0, result["count"])
        self.assertIn("search failed", result["error"])

    def test_web_search_is_registered_for_agent(self):
        tool_names = {tool.name for tool in list_tools()}

        self.assertIn("web_search", tool_names)
