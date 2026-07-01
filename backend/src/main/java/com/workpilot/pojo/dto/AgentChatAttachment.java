package com.workpilot.pojo.dto;

/**
 * Agent 单轮聊天附件上下文：描述本轮上传附件，并携带可选的文本解析结果。
 */
public record AgentChatAttachment(
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        String contentText,
        long fileSize,
        int charCount,
        boolean truncated
) {
    public AgentChatAttachment {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        contentText = contentText == null ? "" : contentText;
        fileSize = Math.max(fileSize, 0L);
        charCount = Math.max(charCount, contentText.length());
    }
}