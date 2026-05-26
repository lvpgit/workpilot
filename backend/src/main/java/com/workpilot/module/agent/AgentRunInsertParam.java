package com.workpilot.module.agent;

public class AgentRunInsertParam {
    private Long id;
    private final String conversationId;
    private final String userMessage;
    private final String finalAnswer;
    private final String status;

    public AgentRunInsertParam(String conversationId, String userMessage, String finalAnswer, String status) {
        this.conversationId = conversationId;
        this.userMessage = userMessage;
        this.finalAnswer = finalAnswer;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getConversationId() {
        return conversationId;
    }

    public String getUserMessage() {
        return userMessage;
    }

    public String getFinalAnswer() {
        return finalAnswer;
    }

    public String getStatus() {
        return status;
    }
}
