# LangChain 工具调用原理

## 当前实现

WorkPilot 当前保留手写工具调用循环，用于理解 Agent Runtime 的底层行为。

相关文件：

```text
ai-service/app/tools/current_time.py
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

对于创建工单、修改状态、执行运维操作等写工具，还需要增加：

- 角色权限校验。
- 参数校验。
- 人工确认。
- 幂等控制。
- 超时和重试。
- 审计日志。
- 工具调用次数限制。
- 敏感信息脱敏。

建议在工具执行器或 LangChain middleware 中统一处理这些能力。
