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
public class AgentConversation {
    private Long id;
    private String conversationId;
    private String ownerUsername;
    private String title;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime lastActiveAt;
    private LocalDateTime deletedAt;
    private Boolean running;
    private String runLockToken;
    private LocalDateTime runLockExpiresAt;
    private LocalDateTime runningStartedAt;
}
