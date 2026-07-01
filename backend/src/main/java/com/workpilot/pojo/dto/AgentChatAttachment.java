package com.workpilot.pojo.dto;

/**
 * Agent 单轮聊天附件上下文：保存附件解析后的文本，供 ai-service 本轮回答使用。
 */
public record AgentChatAttachment(
        String fileName,
        String contentType,
        String objectKey,
        String contentText,
        long fileSize,
        int charCount,
        boolean truncated
) {
    public AgentChatAttachment {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        objectKey = objectKey == null ? "" : objectKey;
        contentText = contentText == null ? "" : contentText;
        fileSize = Math.max(fileSize, 0L);
        charCount = Math.max(charCount, contentText.length());
    }
}
