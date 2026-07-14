from pathlib import Path
from typing import Literal

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict

AI_SERVICE_ROOT = Path(__file__).resolve().parents[1]


class Config(BaseSettings):
    """Base configuration."""

    model_config = SettingsConfigDict(
        env_file=AI_SERVICE_ROOT / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # 自动加载环境变量，优先级：环境变量 > .env文件 > 默认值
    llm_provider: str = "openai"
    llm_model: str = "gpt-4.1-mini"
    openai_api_key: str = ""
    openai_base_url: str = "https://api.openai.com/v1"
    
    embedding_provider: str = "openai"
    embedding_model: str = "text-embedding-3-small"
    embedding_base_url: str = "https://api.openai.com/v1"
    sparse_embedding_model: str = "Qdrant/bm25"
    sparse_embedding_model_path: str | None = None

    qdrant_url: str = "http://localhost:6333"
    qdrant_collection: str = "workpilot_knowledge_chunks_hybrid"

    backend_base_url: str = "http://localhost:8080/api"
    backend_request_timeout_seconds: int = Field(default=10, ge=1)
    agent_tool_internal_token: str = "dev-agent-tool-token"

    db_name: str = "workpilot"
    db_host: str = "localhost"
    db_port: int = 3306
    db_user: str = "lvpin"
    db_password: str = "123456"

    rag_top_k: int = 5
    rag_score_threshold: float = 0.65
    rag_hybrid_enabled: bool = True
    rag_keyword_top_k: int = Field(default=20, ge=1)
    rag_keyword_candidate_limit: int = Field(default=500, ge=1)
    rag_hybrid_rrf_k: int = Field(default=60, ge=1)
    rag_rerank_enabled: bool = True
    rag_rerank_provider: Literal["llm", "model"] = "llm"
    rag_rerank_model: str = "BAAI/bge-reranker-v2-m3"
    rag_rerank_model_path: str | None = None
    rag_rerank_passage_max_chars: int = Field(default=1200, ge=1)
    rag_rerank_top_n: int = 3
    rag_rerank_score_threshold: float = 0.5
    rag_query_rewrite_enabled: bool = True
    rag_query_rewrite_history_limit: int = Field(default=5, ge=1)
    rag_context_reuse_enabled: bool = True

    checkpointer_provider: Literal["memory", "redis"] = "memory"
    checkpoint_redis_url: str = "redis://:123456@localhost:6380"
    checkpoint_ttl_minutes: int = Field(default=10080, ge=1) # 过期时间： 7 days
    checkpoint_refresh_on_read: bool = True # 读取时刷新TTL，保持活跃会话不过期

    AGENT_CONTEXT_MAX_MESSAGES:int=Field(default=48, ge=1) #llm调用时，传入的消息列表最大长度，超过后会被截断
    AGENT_CONTEXT_RECENT_MESSAGES:int=Field(default=32, ge=1) #llm调用时，传入的消息列表中，最近的消息数量，超过后会被截断。配合AGENT_CONTEXT_MAX_MESSAGES使用，优先保留最近的消息
    AGENT_CONTEXT_MAX_CHARS:int=Field(default=24000, ge=1) #llm调用时，传入的消息列表中，消息内容的最大字符数，超过后会删除非必保留的最近消息。

    AGENT_SUMMARY_ENABLED: bool = Field(default=True) #是否启用对话总结功能，在消息列表过长时总结对话历史，减少消息数量和字符数
    AGENT_SUMMARY_TRIGGER_MESSAGES: int = Field(default=40, ge=2) #触发对话总结的消息数量阈值，当消息列表长度超过该值时，进行对话总结
    AGENT_SUMMARY_KEEP_MESSAGES: int = Field(default=24, ge=1) #对话总结后，保留的消息数量
    AGENT_SUMMARY_MAX_CHARS: int = Field(default=4000, ge=1) #总结结果的最大字符数
    VISION_SUMMARY_MAX_CHARS: int = Field(default=1200, ge=1) #图片/PDF页面/视频帧摘要的最大字符数
    MULTIMODAL_EMBEDDING_ENABLED: bool = Field(default=True) #是否启用多模态图文 embedding 接口
    MULTIMODAL_EMBEDDING_MODEL: str = "jinaai/jina-clip-v2" #多模态图文 embedding 模型名
    MULTIMODAL_EMBEDDING_MODEL_PATH: str | None = None #本地模型路径，配置后优先使用本地路径
    MULTIMODAL_EMBEDDING_VECTOR_SIZE: int = Field(default=1024, ge=1) #写入多模态向量库的向量维度
    MULTIMODAL_EMBEDDING_DEVICE: str = "auto" #多模态 embedding 推理设备：auto/cuda/cpu
    MULTIMODAL_ASSET_SEARCH_ENABLED: bool = Field(default=True) #是否在 Agent 主链路中启用历史图片资源检索
    MULTIMODAL_ASSET_SEARCH_TOP_K: int = Field(default=3, ge=1) #Agent 主链路默认召回的历史图片资源数量
    MULTIMODAL_ASSET_SEARCH_TIMEOUT_SECONDS: int = Field(default=60, ge=1) #多模态资源检索超时时间，首次模型冷加载可能较慢
    MULTIMODAL_ASSET_IMAGE_INPUT_ENABLED: bool = Field(default=True) #是否将命中的历史图片重新作为 image_url 传给 Vision LLM
    MULTIMODAL_ASSET_IMAGE_INPUT_MAX_COUNT: int = Field(default=1, ge=1) #单轮最多重传给 Vision LLM 的历史图片数量
    log_level: str = "INFO"

    WEB_SEARCH_ENABLED: bool = Field(default=True)
    WEB_SEARCH_PROVIDER: str = "TAVILY"
    WEB_SEARCH_MAX_RESULTS: int = Field(default=5, ge=1)
    TAVILY_API_KEY: str = ""


config = Config()
