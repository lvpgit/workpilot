from contextlib import asynccontextmanager
import json

from fastapi import FastAPI, Header
from fastapi.responses import StreamingResponse

from app.logging_config import configure_logging
from app.observability import build_health_status
from app.agent.multimodal_embedding import embed_multimodal_image, embed_multimodal_text
from app.agent.vision_summary import summarize_image
from app.config import config
from app.agent.tool_context import GRANT_HEADER, ToolContext
from app.rag.embedding_client import embed_knowledge_text
from app.schemas import (
    AgentChatRequest,
    AgentChatResponse,
    AgentResumeRequest,
    KnowledgeEmbeddingRequest,
    KnowledgeEmbeddingResponse,
    MultimodalEmbeddingResponse,
    MultimodalImageEmbeddingRequest,
    MultimodalTextEmbeddingRequest,
    VisionSummaryRequest,
    VisionSummaryResponse,
)

configure_logging()

from app.agent.workflow import (
    delete_agent_checkpoint,
    initialize_agent,
    run_agent,
    run_agent_resume_stream,
    run_agent_stream,
    shutdown_agent,
)


@asynccontextmanager
async def lifespan(_: FastAPI):
    initialize_agent() #fastapi应用启动时调用initialize_agent函数，初始化checkpointer并编译agent
    try:
        yield # 这里yield后面没有内容，因为我们不需要在应用上下文中传递任何对象，我们只需要在应用启动时执行initialize_agent，在应用关闭时执行shutdown_agent
    finally:
        shutdown_agent() #fastapi应用关闭时调用shutdown_agent函数，确保资源正确释放


app = FastAPI(title="WorkPilot AI Service", version="0.1.0", lifespan=lifespan)


@app.get("/health")
def health() -> dict[str, str | bool | int | float]:
    return build_health_status()


@app.post("/agent/chat", response_model=AgentChatResponse)
def chat(
    request: AgentChatRequest,
    grant: str | None = Header(default=None, alias=GRANT_HEADER, include_in_schema=False),
) -> AgentChatResponse:
    """按用户问题和独立的本次执行委托调用图，返回同步回答。"""
    return run_agent(request, ToolContext(grant))


@app.post("/embeddings/knowledge", response_model=KnowledgeEmbeddingResponse)
def create_knowledge_embedding(request: KnowledgeEmbeddingRequest) -> KnowledgeEmbeddingResponse:
    """为知识库索引生成 dense 和 sparse 两种向量。"""
    dense, sparse = embed_knowledge_text(request.text)
    return KnowledgeEmbeddingResponse(dense=dense, sparse=sparse)


@app.post("/attachments/vision-summary", response_model=VisionSummaryResponse)
def create_vision_summary(request: VisionSummaryRequest) -> VisionSummaryResponse:
    """为图片、PDF 页面图或视频关键帧生成可持久化的视觉摘要。"""
    return VisionSummaryResponse(summary=summarize_image(request))


@app.post("/embeddings/multimodal/image", response_model=MultimodalEmbeddingResponse)
def create_multimodal_image_embedding(request: MultimodalImageEmbeddingRequest) -> MultimodalEmbeddingResponse:
    """为图片、PDF 页面图或视频关键帧生成图文对齐 image embedding。"""
    vector = embed_multimodal_image(request)
    return MultimodalEmbeddingResponse(vector=vector, model=config.MULTIMODAL_EMBEDDING_MODEL_PATH or config.MULTIMODAL_EMBEDDING_MODEL, dimension=len(vector))


@app.post("/embeddings/multimodal/text", response_model=MultimodalEmbeddingResponse)
def create_multimodal_text_embedding(request: MultimodalTextEmbeddingRequest) -> MultimodalEmbeddingResponse:
    """为文搜图查询生成图文对齐 text embedding。"""
    vector = embed_multimodal_text(request.text)
    return MultimodalEmbeddingResponse(vector=vector, model=config.MULTIMODAL_EMBEDDING_MODEL_PATH or config.MULTIMODAL_EMBEDDING_MODEL, dimension=len(vector))


def format_sse_event(event: dict) -> str:
    """将 Agent 事件格式化为浏览器 EventSource 可消费的 SSE 文本。"""
    event_type = event.get("type", "message")
    data = json.dumps(event, ensure_ascii=False)
    return f"event: {event_type}\ndata: {data}\n\n"


@app.post("/agent/chat/stream")
async def chat_stream(
    request: AgentChatRequest,
    grant: str | None = Header(default=None, alias=GRANT_HEADER, include_in_schema=False),
) -> StreamingResponse:
    """启动 Agent 流式对话，并通过 SSE 推送执行步骤和回答增量。"""
    def event_generator():
        """逐条读取 Agent 流式事件并转成 SSE 文本块。"""
        for event in run_agent_stream(request, ToolContext(grant)):  #返回的是python字典
            yield format_sse_event(event)

    # StreamingResponse 是 FastAPI 里实现“流式 HTTP 响应”的核心工具
    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache"},
    )


@app.post("/agent/chat/resume/stream")
async def chat_resume_stream(
    request: AgentResumeRequest,
    grant: str | None = Header(default=None, alias=GRANT_HEADER, include_in_schema=False),
) -> StreamingResponse:
    """恢复处于人工确认中断状态的 Agent，并通过 SSE 推送后续执行事件。"""
    def event_generator():
        """逐条读取 Agent resume 后的流式事件并转成 SSE 文本块。"""
        for event in run_agent_resume_stream(request, ToolContext(grant)):
            yield format_sse_event(event)

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache"},
    )


@app.delete("/agent/checkpoints/{conversation_id}")
def delete_checkpoint(conversation_id: str) -> dict[str, str | bool]:
    delete_agent_checkpoint(conversation_id)
    return {
        "conversation_id": conversation_id,
        "deleted": True,
    }

if __name__ == "__main__":
    import uvicorn

    uvicorn.run("app.main:app", host="127.0.0.1", port=8001)
