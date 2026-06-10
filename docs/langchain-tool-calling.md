# LangChain 工具调用原理

## 当前实现

WorkPilot 当前保留手写工具调用循环，用于理解 Agent Runtime 的底层行为。

相关文件：

```text
ai-service/app/tools/current_time.py
ai-service/app/tools/search_tickets.py
ai-service/app/tools/request_create_ticket.py
ai-service/app/tools/update_ticket_status.py
ai-service/app/tools/__init__.py
ai-service/app/agent/tool_executor.py
ai-service/app/agent/nodes.py
ai-service/app/agent/workflow.py
```

当前链路：

```text
用户问题
-> bind_tools
-> 首次调用 LLM
-> LLM 返回普通回答或 tool_calls
-> 白名单执行器校验并调用工具
-> 构造 ToolMessage
-> 将 ToolMessage 回传给 LLM
-> LLM 生成最终回答
```

## 使用 @tool 定义工具

示例：

```python
from langchain_core.tools import tool


@tool
def get_current_time(timezone: str = "Asia/Shanghai") -> dict[str, str]:
    """获取指定 IANA 时区的当前时间。"""
    ...
```

`@tool` 会将普通 Python 函数转换为 LangChain `BaseTool`。

LangChain 会根据函数名、docstring、参数类型标注和默认值生成工具描述与参数 schema。这些信息会直接影响模型是否能够正确选择和调用工具。

## bind_tools 做了什么

项目中会执行：

```python
llm_with_tools = get_llm_model().bind_tools(list_tools())
```

`bind_tools()` 不会立即执行工具。它会将工具名称、描述和参数 schema 绑定到模型请求中，让支持 function calling 的模型知道当前有哪些工具可用。

模型可以直接返回文本，也可以返回结构化调用：

```python
{
    "id": "call-1",
    "name": "get_current_time",
    "args": {
        "timezone": "Asia/Shanghai"
    }
}
```

## AIMessage.tool_calls

首次调用模型：

```python
response = llm_with_tools.invoke(messages)
```

模型要求调用工具时，LangChain 会将请求标准化到：

```python
response.tool_calls
```

它是一个列表。一个模型响应可能同时请求多个工具，因此执行器按列表处理。

## 工具白名单

项目中的 `tool_executor.py` 会按名称查找工具：

```python
_TOOLS_BY_NAME = {tool.name: tool for tool in AGENT_TOOLS}
```

只有白名单内的工具允许执行。这样可以拒绝不存在或不允许调用的工具，并为权限、审计和人工确认预留统一入口。

执行工具：

```python
result = selected_tool.invoke(arguments)
```

## ToolMessage 的作用

工具执行完成后，需要将结果回传给模型：

```python
ToolMessage(
    content=json.dumps(result, ensure_ascii=False),
    tool_call_id=tool_call_id,
    name=tool_name,
)
```

`tool_call_id` 用于标识结果对应哪个工具请求。模型可能一次请求多个工具，因此这个关联字段不能省略。

回传后再次调用模型：

```python
response = llm_with_tools.invoke([
    *messages,
    first_response,
    *tool_messages,
])
```

模型会根据工具结果生成最终回答。

## 当前已接入的工具

### get_current_time

`get_current_time` 是基础只读工具，用于验证 LLM 是否能按需生成工具调用参数、执行工具并基于
`ToolMessage` 生成最终回答。

### search_tickets

`search_tickets` 是当前第一业务只读工具，用于查询 WorkPilot 工单。

工具参数：

```text
keyword: 可选，匹配工单标题或描述
status: 可选，OPEN / IN_PROGRESS / RESOLVED / CLOSED
priority: 可选，LOW / MEDIUM / HIGH / URGENT
limit: 可选，默认 10，超过 50 时按 50 查询
```

当前实现路径：

```text
LLM 生成 search_tickets tool_call
-> ai-service/app/tools/search_tickets.py
-> backend GET /api/internal/agent-tools/tickets/search
-> TicketService.search(...)
-> TicketMapper.search(...)
-> 返回 TicketResponse 列表
-> 工具结果写入 ToolMessage
-> LLM 基于工单列表生成自然语言回答
```

工单业务数据查询会在 `decide_retrieval_node` 阶段通过信息来源路由跳过 RAG：

```text
用户问“最近有哪些高优先级工单？”
-> source_route=tool
-> tool_hint=search_tickets
-> retrieval_route=skip
-> retrieval_reason=问题是工单业务数据查询，应跳过知识库检索并优先使用 search_tickets 工具
-> call_llm_node 进入工具选择
-> search_tickets 查询 backend
-> steps 增加 tool_call=search_tickets 和 tool_result_count=N
```

### web_search

`web_search` 是当前外部只读工具，用于查询互联网实时信息、最新消息、新闻资讯和公开产品动态。

工具参数：

```text
query: 必填，联网搜索关键词
max_results: 可选，默认使用系统配置，超过 10 时按 10 查询
```

配置项：

```text
WEB_SEARCH_ENABLED=true
WEB_SEARCH_PROVIDER=TAVILY
WEB_SEARCH_MAX_RESULTS=5
TAVILY_API_KEY=
```

当前实现路径：

```text
LLM 生成 web_search tool_call
-> ai-service/app/tools/web_search.py
-> Tavily 搜索接口
-> 返回 title/url/content/score/published_date 等结构化结果
-> 工具结果写入 ToolMessage
-> LLM 基于搜索结果生成自然语言回答
```

联网搜索类问题会在 `decide_retrieval_node` 阶段通过信息来源路由跳过 RAG：

```text
用户问“最近有什么 AI 相关的消息？”
-> source_route=tool
-> tool_hint=web_search
-> retrieval_route=skip
-> retrieval_reason=问题涉及外部互联网或最新信息，应跳过知识库检索并优先使用 web_search 工具
-> call_llm_node 进入工具选择
-> web_search 查询 Tavily
-> steps 增加 tool_call=web_search 和 tool_result_count=N
```

`web_search` 不用于查询 WorkPilot 内部工单，也不替代企业知识库制度内容问答；内部知识仍优先走 RAG。

### create_ticket

`create_ticket` 是当前第一个敏感写工具，用于由 Agent 提议创建真实工单。它不会像只读工具一样直接执行，
而是先进入 LangGraph 人工确认节点。

工具参数：

```text
title: 工单标题
description: 工单描述
priority: LOW / MEDIUM / HIGH / URGENT
```

当前实现路径：

```text
LLM 生成 create_ticket tool_call
-> route_after_llm 识别该工具需要人工确认
-> human_approval_node 调用 interrupt(payload)
-> 前端展示确认卡片
-> 用户 approve / reject / edit
-> backend POST /api/agent/runs/{runId}/resume
-> ai-service Command(resume=decision)
-> execute_approved_action_node 根据人工决策执行或取消 create_ticket
-> ai-service/app/tools/request_create_ticket.py
-> backend POST /api/internal/agent-tools/tickets
-> TicketService.create(...)
-> 工具结果写入 ToolMessage
-> LLM 基于执行结果生成最终回答
```

`approve` 会按原始 payload 创建工单，`edit` 会用前端编辑后的 payload 创建工单，`reject` 不会调用
backend 创建接口，而是生成一个取消结果交回 LLM。

该工具说明了当前写工具的推荐边界：ai-service 不直接写业务数据库，真实写操作仍通过 backend 内部接口完成，
并由 backend 维护业务校验、审计和后续权限扩展。

### update_ticket_status

`update_ticket_status` 是工单状态更新工具，用于由 Agent 提议修改真实工单状态。

工具参数：

```text
ticket_id: 工单 ID
status: OPEN / IN_PROGRESS / RESOLVED / CLOSED
```

当前实现路径：

```text
LLM 生成 update_ticket_status tool_call
-> execute_tools_node 调用白名单工具执行器
-> ai-service/app/tools/update_ticket_status.py
-> 工具内部调用 interrupt(payload)
-> 前端展示确认卡片
-> 用户 approve / reject / edit
-> backend POST /api/agent/runs/{runId}/resume
-> ai-service Command(resume=decision)
-> 工具再次执行到 interrupt(...) 时拿到人工决策
-> approve / edit 时调用 backend PATCH /api/internal/agent-tools/tickets/{id}/status
-> TicketService.updateStatus(...) 执行状态流转校验和写库
-> 工具结果写入 ToolMessage
-> LLM 基于执行结果生成最终回答
```

这个工具和 `create_ticket` 的主要区别是人工确认位置不同：

```text
create_ticket：route_after_llm -> human_approval_node -> execute_approved_action_node
update_ticket_status：execute_tools_node -> 工具函数内部 interrupt -> 工具函数内部继续执行
```

工具内部 `interrupt(...)` 会抛出 `GraphInterrupt` 作为 LangGraph 暂停信号。因此 `execute_tools_node`
必须单独放行 `GraphInterrupt`，不能把它当成普通工具异常转换为 fallback。

### 工具失败结果

当前工单相关工具会尽量把 backend 调用失败转换为结构化工具结果，而不是直接抛异常阻断 Agent：

```json
{
  "updated": false,
  "cancelled": false,
  "ticket_id": 1,
  "status": "IN_PROGRESS",
  "error_type": "http_error",
  "error": "..."
}
```

这样工具执行器仍会生成 `ToolMessage`，LLM 可以基于失败原因继续回答用户，例如说明状态流转不合法、
backend 暂时不可用或内部接口返回异常。

工具执行器当前保留两个入口：

- `execute_tool_calls(...)`：返回 `list[ToolMessage]`，兼容旧的手写 LLM 工具循环。
- `execute_tool_calls_with_observations(...)`：返回 `ToolMessage` 列表和 `tool_observations`，供 LangGraph
  `execute_tools_node` 写入 State，并最终追加到前端 `steps`。

这里没有让 ai-service 直接连接 MySQL。原因是工单属于 backend 业务域，backend 负责统一维护业务规则、
权限边界、字段结构和后续审计能力。ai-service 只通过 backend 内部接口查询或修改业务数据。

内部接口使用 `X-Internal-Agent-Token` 鉴权。该 token 通过 backend 的 `AGENT_TOOL_INTERNAL_TOKEN`
和 ai-service 的 `AGENT_TOOL_INTERNAL_TOKEN` 保持一致。

## 当前限制

当前最多执行一轮工具调用：

```text
LLM -> tools -> LLM -> 最终回答
```

暂未支持：

```text
LLM -> tool A -> LLM -> tool B -> LLM -> 最终回答
```

这是有意保留的限制，便于学习流程并避免循环失控。

## create_agent 封装了什么

LangChain 官方提供：

```python
from langchain.agents import create_agent

agent = create_agent(
    model=model,
    tools=tools,
    system_prompt=system_prompt,
)
```

它会自动处理模型调用、工具执行、`ToolMessage` 回传和循环停止条件。

当前手写实现适合学习和早期验证。后续工具数量增加后，可以迁移到 `create_agent`，减少重复维护。

关于 LangChain `messages`、普通模型 `invoke(...)`、LangGraph `invoke(...)` 和 `create_agent(...).invoke(...)`
返回结构的区别，参见 `docs/langchain-messages-and-agents.md`。

## 与短期记忆的关系

当前工具调用已经位于 LangGraph 工作流中。`AIMessage.tool_calls` 和执行后的 `ToolMessage` 会进入
`messages` channel，并由 checkpointer 随 thread State 一起保存。

这意味着工具结果也属于上下文治理范围。后续需要按业务价值、体积和敏感程度决定：

- 是否跨轮保留。
- 是否裁剪或摘要。
- 是否在写入 checkpoint 前脱敏。
- 是否只保留结构化结果，而不是完整原始响应。

## 企业项目还需要补什么

对于查询时间、联网搜索等只读工具，可以直接执行。

对于业务数据查询类只读工具，当前推荐走 backend 内部接口，而不是让 ai-service 直接访问业务数据库。
这样可以让业务规则、字段映射、权限边界和后续审计集中在 backend。

对于创建工单、修改状态、执行运维操作等写工具，需要增加：

- 角色权限校验。
- 参数校验。
- 人工确认。
- 幂等控制。
- 超时和重试。
- 审计日志。
- 工具调用次数限制。
- 敏感信息脱敏。

当前 `create_ticket` 已完成节点级人工确认主链路，`update_ticket_status` 已作为工具内部 `interrupt`
样例接入。后续写工具应先选择人工确认形态，再逐步补齐权限、审计、幂等和失败补偿。
