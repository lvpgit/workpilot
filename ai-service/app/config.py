from pydantic_settings import BaseSettings, SettingsConfigDict

class Config(BaseSettings):
    """Base configuration."""

    model_config = SettingsConfigDict(
        env_file=(".env", "../.env"),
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

    qdrant_url: str = "http://localhost:6333"
    qdrant_collection: str = "workpilot_knowledge_chunks_v2"
    
    rag_top_k: int = 5
    rag_score_threshold: float = 0.65
    log_level: str = "INFO"


config = Config()
