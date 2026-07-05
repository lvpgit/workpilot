package com.workpilot.pojo.vo;

/**
 * Agent run 附件派生资源响应：只描述派生资源元数据，不包含资源正文或图片字节。
 */
public record AgentRunDerivedAttachmentResponse(
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        String source,
        int index,
        double timestampSeconds
) {
    public AgentRunDerivedAttachmentResponse {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        source = source == null ? "" : source;
        index = Math.max(index, 0);
        timestampSeconds = Math.max(timestampSeconds, 0D);
    }
}