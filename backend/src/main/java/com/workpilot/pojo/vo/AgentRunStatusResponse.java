package com.workpilot.pojo.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 异步运行状态响应：用于轮询兜底或 SSE 断线后恢复最终结果。
 */
public record AgentRunStatusResponse(
        Long runId,
        String conversationId,
        String status,
        String answer,
        List<String> steps,
        List<String> citations,
        List<AgentRunAttachmentResponse> attachments,
        boolean ticketSuggested,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        LocalDateTime updatedAt
) {
}
