from threading import Lock

from app.agent.checkpointer_factory import is_checkpointer_ready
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


def build_health_status() -> dict[str, str | bool | int | float]:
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
        "ragHybridEnabled": config.rag_hybrid_enabled,
        "ragKeywordTopK": config.rag_keyword_top_k,
        "ragKeywordCandidateLimit": config.rag_keyword_candidate_limit,
        "ragHybridRrfK": config.rag_hybrid_rrf_k,
        "ragRerankEnabled": config.rag_rerank_enabled,
        "ragRerankProvider": config.rag_rerank_provider,
        "ragRerankModel": config.rag_rerank_model,
        "ragRerankModelPathConfigured": bool((config.rag_rerank_model_path or "").strip()),
        "ragRerankPassageMaxChars": config.rag_rerank_passage_max_chars,
        "ragRerankTopN": config.rag_rerank_top_n,
        "ragRerankScoreThreshold": config.rag_rerank_score_threshold,
        "ragQueryRewriteEnabled": config.rag_query_rewrite_enabled,
        "ragQueryRewriteHistoryLimit": config.rag_query_rewrite_history_limit,
        "ragContextReuseEnabled": config.rag_context_reuse_enabled,
        "agentContextMaxMessages": config.AGENT_CONTEXT_MAX_MESSAGES,
        "agentContextRecentMessages": config.AGENT_CONTEXT_RECENT_MESSAGES,
        "agentContextMaxChars": config.AGENT_CONTEXT_MAX_CHARS,
        "agentSummaryEnabled": config.AGENT_SUMMARY_ENABLED,
        "agentSummaryTriggerMessages": config.AGENT_SUMMARY_TRIGGER_MESSAGES,
        "agentSummaryKeepMessages": config.AGENT_SUMMARY_KEEP_MESSAGES,
        "agentSummaryMaxChars": config.AGENT_SUMMARY_MAX_CHARS,
        "checkpointerProvider": config.checkpointer_provider,
        "checkpointerReady": is_checkpointer_ready(),
        "checkpointTtlMinutes": config.checkpoint_ttl_minutes,
        "checkpointRefreshOnRead": config.checkpoint_refresh_on_read,
    }
