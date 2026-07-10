package com.workpilot.pojo.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 运行附件详情响应：包含原始或派生附件资源及其文本处理片段。
 */
public record AgentRunAttachmentDetailResponse(
        Long id,
        Long runId,
        String conversationId,
        Long parentAttachmentId,
        String sourceType,
        String source,
        String fileName,
        String contentType,
        String modality,
        String objectKey,
        Long fileSize,
        String status,
        String errorMessage,
        Integer sourceIndex,
        Double timestampSeconds,
        Integer pageNumber,
        String metadataJson,
        LocalDateTime createdAt,
        List<AgentAttachmentSegmentResponse> segments
) {
    /** 规范化附件片段列表，避免响应中出现 null 集合。 */
    public AgentRunAttachmentDetailResponse {
        segments = segments == null ? List.of() : List.copyOf(segments);
    }
}
