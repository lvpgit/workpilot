package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Agent 附件内容片段：保存 OCR、ASR、文档解析等可读文本，供历史查看和后续入库使用。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentAttachmentSegment {
    private Long id;
    private Long attachmentId;
    private Long runId;
    private String conversationId;
    private String ownerUsername;
    private String segmentType;
    private String title;
    private String content;
    private Integer charCount;
    private Integer sortOrder;
    private Integer pageNumber;
    private Double timestampStartSeconds;
    private Double timestampEndSeconds;
    private Double confidence;
    private String metadataJson;
    private LocalDateTime createdAt;
}
