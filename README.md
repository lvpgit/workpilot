# WorkPilot

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。项目目标不是做一个简单聊天 Demo，而是实现“知识检索、工具调用、工单流转、人机协同、知识沉淀”的完整闭环。

## 技术栈

- 后端业务服务：Spring Boot、MyBatis、Maven、MySQL、Redis
- AI 服务：FastAPI、LangGraph、LangChain、RAG、向量数据库
- 前端后台：Vue 3、TypeScript、Vite
- 基础设施：Docker Compose、MySQL、Redis、MinIO、Qdrant

## 模块边界

```text
web/                 Vue 企业后台
backend/             Spring Boot 业务后端
ai-service/          FastAPI Agent/RAG 服务
infra/mysql/init/    MySQL 初始化脚本
docs/                架构、路线图、接口约定
```

## 本地启动顺序

1. 复制环境变量：

```powershell
Copy-Item .env.example .env
Copy-Item ai-service/.env.example ai-service/.env
```

根目录 `.env` 用于 Docker Compose 和后端，`ai-service/.env` 用于 FastAPI Agent/RAG 服务。
两份本地 `.env` 都不提交到 Git，分别与同目录下的 `.env.example` 保持同步。

2. 启动基础设施：

```powershell
docker compose up -d mysql redis redis-checkpoint minio qdrant
```

3. 启动后端：

```powershell
cd backend
mvn spring-boot:run
```

4. 启动 AI 服务：

```powershell
cd ai-service
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8001
```

5. 启动前端：

```powershell
cd web
npm install
npm run dev
```

## 接口文档

后端启动后可以访问 Swagger UI：

```text
http://localhost:8080/api/swagger-ui/index.html
```

OpenAPI JSON：

```text
http://localhost:8080/api/v3/api-docs
```

## 测试

后端测试：

```powershell
cd backend
mvn test
```

前端构建校验：

```powershell
cd web
npm run build
```

## 第一阶段 MVP

- 用户登录与角色模型
- 知识库文档元数据管理
- Agent 对话入口
- 工单创建与状态流转
- AI 服务提供可替换的 Agent 工作流接口
- 前端完成工作台、知识库、工单三个核心页面

## 后续演进

详见 [docs/roadmap.md](docs/roadmap.md)。
