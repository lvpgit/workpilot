package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

/** Agent 聊天请求 DTO：使用 record 作为不可变入参对象。 */
public record AgentChatRequest(
        @NotBlank(message = "会话 ID 不能为空") String conversationId,
        @NotBlank(message = "用户消息不能为空") String message,
        List<AgentChatAttachment> attachments
) {
    public AgentChatRequest {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    /** 兼容不带附件的普通聊天请求。 */
    public AgentChatRequest(String conversationId, String message) {
        this(conversationId, message, List.of());
    }
}
