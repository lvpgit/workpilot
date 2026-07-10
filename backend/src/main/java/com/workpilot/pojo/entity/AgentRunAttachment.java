package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Agent 运行附件资源：记录原始附件和派生附件在对象存储中的位置及归属信息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRunAttachment {
    private Long id;
    private Long runId;
    private String conversationId;
    private String ownerUsername;
    private Long parentAttachmentId;
    private String sourceType;
    private String source;
    private String fileName;
    private String contentType;
    private String modality;
    private String objectKey;
    private Long fileSize;
    private String status;
    private String errorMessage;
    private Integer sourceIndex;
    private Double timestampSeconds;
    private Integer pageNumber;
    private String metadataJson;
    private LocalDateTime createdAt;
}
