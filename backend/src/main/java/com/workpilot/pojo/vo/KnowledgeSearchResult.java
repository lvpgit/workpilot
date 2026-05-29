package com.workpilot.pojo.vo;

public record KnowledgeSearchResult(
        Long documentId,
        String documentTitle,
        String fileName,
        Long chunkId,
        Integer chunkIndex,
        String content,
        Integer charCount,
        Double score
) {
}
