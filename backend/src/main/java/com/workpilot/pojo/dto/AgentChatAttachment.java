package com.workpilot.pojo.dto;

import java.util.List;

/**
 * Agent 单轮聊天附件上下文：描述本轮上传附件，并携带可选的文本解析结果和派生资源。
 */
public record AgentChatAttachment(
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        String contentText,
        long fileSize,
        int charCount,
        boolean truncated,
        String status,
        String errorMessage,
        List<AgentDerivedAttachment> derivedAttachments,
        String visionSummary
) {
    /** 兼容旧调用点：未显式传状态时根据是否截断给出基础状态。 */
    public AgentChatAttachment(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            String contentText,
            long fileSize,
            int charCount,
            boolean truncated
    ) {
        this(fileName, contentType, modality, objectKey, contentText, fileSize, charCount, truncated, truncated ? "truncated" : "parsed", "", List.of(), "");
    }

    /** 兼容旧调用点：没有派生资源时默认空列表。 */
    public AgentChatAttachment(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            String contentText,
            long fileSize,
            int charCount,
            boolean truncated,
            String status,
            String errorMessage
    ) {
        this(fileName, contentType, modality, objectKey, contentText, fileSize, charCount, truncated, status, errorMessage, List.of(), "");
    }

    /** 兼容旧调用点：有派生资源但未生成原始附件视觉摘要时默认空字符串。 */
    public AgentChatAttachment(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            String contentText,
            long fileSize,
            int charCount,
            boolean truncated,
            String status,
            String errorMessage,
            List<AgentDerivedAttachment> derivedAttachments
    ) {
        this(fileName, contentType, modality, objectKey, contentText, fileSize, charCount, truncated, status, errorMessage, derivedAttachments, "");
    }

    public AgentChatAttachment {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        contentText = contentText == null ? "" : contentText;
        fileSize = Math.max(fileSize, 0L);
        charCount = Math.max(charCount, contentText.length());
        status = status == null || status.isBlank() ? (truncated ? "truncated" : "parsed") : status;
        errorMessage = errorMessage == null ? "" : errorMessage;
        derivedAttachments = derivedAttachments == null ? List.of() : List.copyOf(derivedAttachments);
        visionSummary = visionSummary == null ? "" : visionSummary;
    }
}
