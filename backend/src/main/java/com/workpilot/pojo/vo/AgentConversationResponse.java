package com.workpilot.pojo.vo;

import com.workpilot.pojo.entity.AgentConversation;

import java.time.LocalDateTime;

public record AgentConversationResponse(
        String conversationId,
        String title,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        LocalDateTime lastActiveAt
) {
    /** 将数据库会话实体转换为前端可见的会话响应，不暴露 owner_username。 */
    public static AgentConversationResponse from(AgentConversation conversation) {
        return new AgentConversationResponse(
                conversation.getConversationId(),
                conversation.getTitle(),
                conversation.getStatus(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt(),
                conversation.getLastActiveAt()
        );
    }
}
