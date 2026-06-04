# 开发路线图

## 已完成：Phase 1 能跑通的闭环

- 后端健康检查、工单基础接口、知识库基础接口、Agent 转发接口
- AI 服务提供 `/agent/chat` 接口，先返回可解释的模拟工作流结果
- 前端完成后台骨架、工作台、知识库、工单页面
- Docker Compose 启动 MySQL、Redis、MinIO、Qdrant

## 已完成：Phase 2 企业后端基本功

- RBAC 权限模型
- MyBatis 接入真实表
- 工单状态机
- 操作审计日志
- Redis 会话缓存
- OpenAPI 接口文档

## 已完成：Phase 3 RAG 与质量控制

- 文档上传到 MinIO
- 文档解析、切分、向量化
- Qdrant 检索
- 答案引用来源展示
- 检索质量评价
- 检索路由、query rewrite、向量阈值过滤和 LLM rerank

## 已完成：Phase 4 LangGraph 短期记忆持久化

- `conversation_id -> thread_id`
- `messages` 与精简 `conversation_history`
- 单轮临时状态重置
- 前端生成会话 ID，并支持新建会话
- 独立 `redis:8.2.6` checkpoint 服务
- memory/Redis checkpointer factory
- 7 天 TTL、读取续期、跨 ai-service 重启恢复和会话隔离
- `/health` 暴露 checkpointer provider 与 ready 状态

## 当前收尾：Phase 5 长对话上下文治理

- 已完成阶段一：`call_llm_node` 调用 LLM 前构建受控上下文窗口，避免完整 `messages` 无限发送给模型
- 已完成阶段一：保留首条 system prompt、当前用户问题、最近消息和尾部工具调用链
- 已完成阶段一：上下文窗口默认值调整为 `48` 条消息上限、最近 `32` 条消息和 `24000` 字符上限，并同步到 `ai-service/.env.example`
- 已完成阶段一：同一会话内 RAG 追问会优先判断并复用最近知识片段，足够回答时跳过重复 Qdrant 检索
- 已完成阶段一：Agent 响应 `steps` 暴露 `retrieval_route`、`retrieval_reason`、`retrieval_query` 和 `retrieval_error`
- 已完成阶段一：`/health` 暴露上下文窗口配置和 `RAG_CONTEXT_REUSE_ENABLED`
- 已完成阶段二：`summarize_messages_node` 会在消息过多时生成 `conversation_summary`，并用 `RemoveMessage` 删除较早消息
- 已完成阶段二：`call_llm_node` 会在 LLM 输入中临时注入较早对话摘要，不把摘要写回 `messages`
- 已完成阶段二：`/health` 暴露摘要开关、触发阈值、保留消息数和摘要最大长度
- 已完成阶段二：`docs/langgraph-memory.md` 已记录 checkpointer 创建/复用时机，以及摘要只影响最新 State 和后续 checkpoint 的原理
- 待验证：前端多轮 RAG 追问下的最近知识片段复用命中率和误复用率
- 待验证：开启 Redis checkpointer 后做真实长对话跨重启验收
- 待验证：摘要后的普通对话、RAG 追问和工具调用真实联调

## 已完成：Phase 6 会话安全与 checkpoint 清理

- 已完成会话归属模型：新增 `agent_conversations` 表，`agent_runs` 补充 `owner_username`
- 已新增 `AgentConversation` 实体、`AgentConversationMapper` 和启动时 schema initializer
- 已完成 `AgentConversationService`，支持创建、列表、归属校验、touch 和软删除
- 已新增 `POST /api/agent/conversations` 和 `GET /api/agent/conversations`
- 已将 `POST /api/agent/chat` 接入用户归属校验，并写入 `agent_runs.owner_username`
- 前端已切换为通过后端创建、查询和选择 Agent 会话，不再自行生成可用的 `conversationId`
- ai-service 已新增 `DELETE /agent/checkpoints/{conversation_id}`，用于删除 LangGraph checkpoint thread
- backend 已新增 `DELETE /api/agent/conversations/{conversationId}`，并调用 ai-service checkpoint 清理接口
- 前端已新增删除/清除会话入口，删除后会自动切换或新建会话
- 已完成真实联调：创建/选择会话、运行 Agent、归属校验、删除业务会话和 checkpoint 清理流程均已通过

## 当前：Phase 6.5 并发治理

- 在多标签页、自动重试或多实例部署前，为同一 `thread_id` 增加串行化或并发控制
- 已完成底座：`agent_conversations` 新增运行锁字段，启动时可为旧表补字段，Mapper 已提供抢锁和释放锁的原子 SQL
- 已完成服务端接入：`AgentConversationService` 和 `AgentService.chat(...)` 使用运行锁包裹 ai-service 调用，成功和异常都会释放锁
- 删除运行中的会话会返回 `409 CONFLICT`
- 已完成前端接入：`409 CONFLICT` 会展示会话处理中提示，Agent 运行中禁用会话切换、新建和删除
- 已完成真实多标签页联调：同一会话同时发起两个 Agent 请求时，第二个请求会被服务端运行锁拦截，并在前端展示处理中提示

## 后续：Phase 7 Agent 工具调用增强

- 扩充联网搜索、工单查询等只读工具
- 为写操作工具增加权限控制、审计和幂等
- 人工确认节点
- 真实 Agent 节点执行轨迹落库

## 后续：Phase 8 项目作品化

- 完整部署文档
- 架构图、流程图、数据库设计
- 演示数据
- 简历项目描述
- 核心难点复盘
