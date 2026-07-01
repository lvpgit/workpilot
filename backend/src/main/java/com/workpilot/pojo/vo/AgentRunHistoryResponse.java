package com.workpilot.pojo.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 历史会话结果。
 */
public record AgentRunHistoryResponse(
        Long runId,
        String conversationId,
        String userMessage,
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
