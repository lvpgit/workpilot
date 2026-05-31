from threading import Lock

from app.config import config

_fallback_count = 0
_fallback_count_lock = Lock()


def record_llm_fallback() -> None:
    global _fallback_count
    with _fallback_count_lock:
        _fallback_count += 1


def get_llm_fallback_count() -> int:
    with _fallback_count_lock:
        return _fallback_count


def build_health_status() -> dict[str, str | bool | int]:
    return {
        "service": "workpilot-ai-service",
        "status": "UP",
        "llmProvider": config.llm_provider,
        "llmModel": config.llm_model,
        "llmConfigured": bool(config.openai_api_key.strip()),
        "llmFallbackCount": get_llm_fallback_count(),
        "qdrantUrl": config.qdrant_url,
        "qdrantCollection": config.qdrant_collection,
        "ragTopK": config.rag_top_k,
        "ragScoreThreshold": config.rag_score_threshold,
        "ragRerankEnabled": config.rag_rerank_enabled,
        "ragRerankTopN": config.rag_rerank_top_n,
        "ragRerankScoreThreshold": config.rag_rerank_score_threshold,
        "ragQueryRewriteEnabled": config.rag_query_rewrite_enabled,
        "ragQueryRewriteHistoryLimit": config.rag_query_rewrite_history_limit,
    }
