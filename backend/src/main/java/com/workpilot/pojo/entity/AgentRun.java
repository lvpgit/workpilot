package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRun {
    private Long id;
    private String conversationId;
    private String ownerUsername;
    /** 稳定的发起人 ID，历史记录缺失时禁止用于工具委托。 */
    private Long ownerUserId;
    private String userMessage;
    private String finalAnswer;
    private String stepsJson;
    private String citationsJson;
    private String attachmentsJson;
    private Boolean ticketSuggested;
    private String errorMessage;
    private String sseToken;
    private LocalDateTime sseTokenExpiresAt;
    /** 当前已接收审批的摘要，供同一决定重试时找回原订阅。 */
    private String resumeHash;
    private String status;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime updatedAt;
    private LocalDateTime createdAt;
}
