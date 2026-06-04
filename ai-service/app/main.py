from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.logging_config import configure_logging
from app.observability import build_health_status
from app.schemas import AgentChatRequest, AgentChatResponse

configure_logging()

from app.agent.workflow import delete_agent_checkpoint, initialize_agent, run_agent, shutdown_agent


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
def chat(request: AgentChatRequest) -> AgentChatResponse:
    return run_agent(request)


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
