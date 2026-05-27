# WorkPilot 交接记录

更新时间：2026-05-26

## 当前项目位置

```text
D:\WorkSpace\agent-project\second-agent
```

## 项目定位

WorkPilot 是一个面向企业内部场景的知识库与工单协同 Agent 平台。

当前主线：

```text
用户提问 -> Agent 分析 -> 运行记录落库 -> 一键创建工单 -> 工单状态流转 -> 后续人工处理和知识沉淀
```

## 当前已完成

### 项目骨架

- `web/`：Vue 3 + TypeScript + Vite
- `backend/`：Spring Boot 3 + Java 21 + MyBatis + MySQL
- `ai-service/`：FastAPI mock Agent 服务
- `infra/`：MySQL、Redis、MinIO、Qdrant
- `docs/`：架构、接口、路线图

### 第一阶段业务闭环

- Agent 对话接口
- 后端调用 AI 服务
- AI 服务不可用时后端 fallback
- Agent 运行记录写入 `agent_runs`
- 工单创建和列表
- 工单状态流转
- Agent 一键创建工单
- 知识库文档创建和列表
- 工单/知识库前端真实创建表单

### 工程基本功

- 统一异常响应：`ApiResponse.ok` / `ApiResponse.fail`
- 全局异常处理：`GlobalExceptionHandler`
- 参数校验错误格式化
- 前端展示后端返回的错误信息
- OpenAPI / Swagger
- `.env`、`.env.example`、`docker-compose.yml`、`application.yml` 默认配置对齐
- 后端基础单元测试
- 操作审计日志：
  - `audit_logs` 表
  - `GET /api/audit/logs`
  - Agent、工单、知识库关键操作写日志
  - 前端“审计日志”页面
- MVP 登录：
  - `POST /api/auth/login`
  - 初始化用户：`admin/admin123`、`operator/operator123`、`viewer/viewer123`
  - 前端登录页、当前用户展示、退出
- 前端角色控制：
  - `ADMIN`：全部操作
  - `OPERATOR`：运行 Agent、创建/处理工单、查看知识库
  - `VIEWER`：查看数据和审计日志，不能创建或修改

## 重要入口

### 项目总览

```text
PROJECT_OVERVIEW.md
```

### API 文档

后端启动后访问：

```text
http://localhost:8080/api/swagger-ui/index.html
```

### 接口约定

```text
docs/api-contract.md
```

### 数据库初始化脚本

```text
infra/mysql/init/001_schema.sql
```

## 验证命令

后端：

```powershell
cd backend
mvn test
```

当前结果：

```text
Tests run: 5, Failures: 0, Errors: 0
BUILD SUCCESS
```

前端：

```powershell
cd web
npm run build
```

当前结果：构建成功。

## 下一步建议继续做

下一步建议做：RBAC 权限模型。

目标：

```text
用户登录 -> 角色识别 -> 接口权限控制 -> 前端按角色展示入口
```

建议实现顺序：

1. 前端请求头带上 `X-Username` 和 `X-User-Role`。
2. 后端增加 `@RequireRole` 和权限拦截器。
3. 审计日志 actor 从 `X-Username` 读取。

## 下一次会话怎么接上

新会话开始后，可以直接说：

```text
请先阅读 HANDOFF.md 和 PROJECT_OVERVIEW.md，然后继续做 RBAC 权限模型。
```

这样即使没有聊天记忆，也可以从项目文档恢复上下文。
