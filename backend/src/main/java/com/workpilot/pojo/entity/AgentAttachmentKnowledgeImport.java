package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Agent 附件入库关系记录：保存附件文本片段导入到知识文档及版本的事实。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentAttachmentKnowledgeImport {
    private Long id;
    private Long runId;
    private String conversationId;
    private String ownerUsername;
    private Long attachmentId;
    private Long segmentId;
    private Long knowledgeDocumentId;
    private Long knowledgeDocumentVersionId;
    private String importMode;
    private String importScope;
    private String createdBy;
    private LocalDateTime createdAt;
}
