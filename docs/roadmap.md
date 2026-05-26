# 开发路线图

## Phase 1: 能跑通的闭环

- 后端健康检查、工单基础接口、知识库基础接口、Agent 转发接口
- AI 服务提供 `/agent/chat` 接口，先返回可解释的模拟工作流结果
- 前端完成后台骨架、工作台、知识库、工单页面
- Docker Compose 启动 MySQL、Redis、MinIO、Qdrant

## Phase 2: 企业后端基本功

- RBAC 权限模型
- MyBatis 接入真实表
- 工单状态机
- 操作审计日志
- Redis 会话缓存
- OpenAPI 接口文档

## Phase 3: RAG

- 文档上传到 MinIO
- 文档解析、切分、向量化
- Qdrant 检索
- 答案引用来源展示
- 检索质量评价

## Phase 4: Agent 工具调用

- 工具注册中心
- 工具权限控制
- LangGraph 多节点工作流
- 人工确认节点
- Agent 执行轨迹落库

## Phase 5: 项目作品化

- 完整部署文档
- 架构图、流程图、数据库设计
- 演示数据
- 简历项目描述
- 核心难点复盘

