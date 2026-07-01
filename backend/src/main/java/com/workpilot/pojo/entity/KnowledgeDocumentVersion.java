package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeDocumentVersion {
    private Long id;
    private Long documentId;
    private Integer versionNo;
    private String contentType;
    private String status;
    private String objectKey;
    private String fileName;
    private Long fileSize;
    private String contentText;
    private String parsedBlocksJson;
    private String indexError;
    private LocalDateTime createdAt;
    private LocalDateTime indexedAt;
}
