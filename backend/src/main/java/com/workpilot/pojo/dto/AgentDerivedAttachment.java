package com.workpilot.pojo.dto;

/**
 * Agent 附件派生资源：描述从原始附件中解析出的可复用子资源，例如视频关键帧图片。
 */
public record AgentDerivedAttachment(
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        String source,
        int index,
        double timestampSeconds
) {
    public AgentDerivedAttachment {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        source = source == null ? "" : source;
        index = Math.max(index, 0);
        timestampSeconds = Math.max(timestampSeconds, 0D);
    }
}