from fastapi import FastAPI

from app.logging_config import configure_logging
from app.observability import build_health_status
from app.schemas import AgentChatRequest, AgentChatResponse

configure_logging()

from app.agent.workflow import run_agent

app = FastAPI(title="WorkPilot AI Service", version="0.1.0")


@app.get("/health")
def health() -> dict[str, str | bool | int]:
    return build_health_status()


@app.post("/agent/chat", response_model=AgentChatResponse)
def chat(request: AgentChatRequest) -> AgentChatResponse:
    return run_agent(request)

if __name__ == "__main__":
    import uvicorn

    uvicorn.run("app.main:app", host="127.0.0.1", port=8001)
