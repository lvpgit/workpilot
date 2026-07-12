package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/**
 * Agent 附件文本片段响应：展示文档解析、OCR、ASR 等附件处理结果。
 */
public record AgentAttachmentSegmentResponse(
        Long id,
        Long attachmentId,
        Long runId,
        String conversationId,
        String segmentType,
        String title,
        String content,
        Integer charCount,
        Integer sortOrder,
        Integer pageNumber,
        Double timestampStartSeconds,
        Double timestampEndSeconds,
        Double confidence,
        String metadataJson,
        LocalDateTime createdAt,
        Boolean imported,
        Long importedDocumentId,
        Long importedDocumentVersionId,
        String importMode,
        LocalDateTime importedAt
) {
}
