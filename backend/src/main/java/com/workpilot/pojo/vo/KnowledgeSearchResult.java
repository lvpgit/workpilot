package com.workpilot.pojo.vo;

public record KnowledgeSearchResult(
        Long documentId,
        Long chunkId,
        Integer chunkIndex,
        String content,
        Integer charCount,
        Double score
) {
}
