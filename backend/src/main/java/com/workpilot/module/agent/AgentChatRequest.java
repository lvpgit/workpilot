package com.workpilot.module.agent;

import jakarta.validation.constraints.NotBlank;

/** Agent 聊天请求 DTO：使用 record 作为不可变入参对象。 */
public record AgentChatRequest(
        @NotBlank String conversationId, // 会话标识，不能为空白
        @NotBlank String message // 用户消息，不能为空白
) {
}
