package com.workpilot.pojo.vo;

/**
 * Agent 异步运行提交响应：返回运行任务 ID 和后续订阅 SSE 所需的短期 token。
 */
public record AgentRunSubmitResponse(
        Long runId,
        String conversationId,
        String status,
        String sseToken
) {
}
