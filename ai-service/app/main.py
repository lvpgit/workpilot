from fastapi import FastAPI

from app.schemas import AgentChatRequest, AgentChatResponse
from app.agent.workflow import run_agent

app = FastAPI(title="WorkPilot AI Service", version="0.1.0")


@app.get("/health")
def health() -> dict[str, str]:
    return {"service": "workpilot-ai-service", "status": "UP"}


@app.post("/agent/chat", response_model=AgentChatResponse)
def chat(request: AgentChatRequest) -> AgentChatResponse:
    return run_agent(request)

if __name__ == "__main__":
    app.run(host="127.0.0.1", port=8001)