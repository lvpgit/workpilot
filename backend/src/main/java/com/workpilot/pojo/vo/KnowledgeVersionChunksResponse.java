package com.workpilot.pojo.vo;

import com.workpilot.pojo.entity.KnowledgeChunk;

import java.util.List;

public record KnowledgeVersionChunksResponse(
        Long documentId,
        Long versionId,
        List<KnowledgeChunk> chunks
) {
}
