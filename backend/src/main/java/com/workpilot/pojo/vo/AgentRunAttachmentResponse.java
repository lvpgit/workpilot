package com.workpilot.pojo.vo;

import java.util.List;

/**
 * Agent run 附件元数据响应：只描述附件，不包含解析后的正文内容。
 */
public record AgentRunAttachmentResponse(
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        long fileSize,
        int charCount,
        boolean truncated,
        String status,
        String errorMessage,
        List<AgentRunDerivedAttachmentResponse> derivedAttachments
) {
    /** 兼容旧附件元数据 JSON 或旧构造调用：没有状态字段时按截断状态推断。 */
    public AgentRunAttachmentResponse(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            long fileSize,
            int charCount,
            boolean truncated
    ) {
        this(fileName, contentType, modality, objectKey, fileSize, charCount, truncated, truncated ? "truncated" : "parsed", "", List.of());
    }

    /** 兼容旧调用点：没有派生资源时默认空列表。 */
    public AgentRunAttachmentResponse(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            long fileSize,
            int charCount,
            boolean truncated,
            String status,
            String errorMessage
    ) {
        this(fileName, contentType, modality, objectKey, fileSize, charCount, truncated, status, errorMessage, List.of());
    }

    public AgentRunAttachmentResponse {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        fileSize = Math.max(fileSize, 0L);
        charCount = Math.max(charCount, 0);
        status = status == null || status.isBlank() ? (truncated ? "truncated" : "parsed") : status;
        errorMessage = errorMessage == null ? "" : errorMessage;
        derivedAttachments = derivedAttachments == null ? List.of() : List.copyOf(derivedAttachments);
    }
}