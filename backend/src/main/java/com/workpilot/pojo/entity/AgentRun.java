package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRun {
    private Long id;
    private String conversationId;
    private String ownerUsername;
    private String userMessage;
    private String finalAnswer;
    private String status;
}
