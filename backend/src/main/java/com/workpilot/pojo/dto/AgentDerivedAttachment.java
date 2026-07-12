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
        double timestampSeconds,
        String visionSummary
) {
    /** 兼容旧调用点：未生成视觉摘要时使用空字符串。 */
    public AgentDerivedAttachment(
            String fileName,
            String contentType,
            String modality,
            String objectKey,
            String source,
            int index,
            double timestampSeconds
    ) {
        this(fileName, contentType, modality, objectKey, source, index, timestampSeconds, "");
    }

    public AgentDerivedAttachment {
        fileName = fileName == null ? "" : fileName;
        contentType = contentType == null ? "UNKNOWN" : contentType;
        modality = modality == null || modality.isBlank() ? "unknown" : modality;
        objectKey = objectKey == null ? "" : objectKey;
        source = source == null ? "" : source;
        index = Math.max(index, 0);
        timestampSeconds = Math.max(timestampSeconds, 0D);
        visionSummary = visionSummary == null ? "" : visionSummary;
    }
}
