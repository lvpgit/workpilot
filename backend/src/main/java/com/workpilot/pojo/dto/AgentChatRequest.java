package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

/** Agent 聊天请求 DTO：使用 record 作为不可变入参对象。 */
public record AgentChatRequest(
        @NotBlank(message = "会话 ID 不能为空") String conversationId,
        @NotBlank(message = "用户消息不能为空") String message
) {
}
