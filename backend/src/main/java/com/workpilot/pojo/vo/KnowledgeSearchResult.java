package com.workpilot.pojo.vo;

public record KnowledgeSearchResult(
        Long documentId,
        String documentTitle,
        String fileName,
        Long chunkId,
        Integer chunkIndex,
        String chunkType,
        String sectionTitle,
        String headingPath,
        String content,
        Integer charCount,
        Integer startOffset,
        Integer endOffset,
        Integer prevChunkIndex,
        Integer nextChunkIndex,
        Double score
) {
}
