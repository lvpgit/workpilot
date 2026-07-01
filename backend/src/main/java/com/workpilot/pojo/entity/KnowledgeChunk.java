package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class KnowledgeChunk {
    private Long id;
    private Long documentId;
    private Long documentVersionId;
    private Integer chunkIndex;
    private String chunkType;
    private String sectionTitle;
    private String headingPath;
    private String sourceBlockType;
    private String sourceMetadataJson;
    private String content;
    private Integer charCount;
    private Integer startOffset;
    private Integer endOffset;
    private Integer prevChunkIndex;
    private Integer nextChunkIndex;
    private String embeddingStatus;
    private String vectorId;
    private LocalDateTime indexedAt;
    private LocalDateTime createdAt;
}
