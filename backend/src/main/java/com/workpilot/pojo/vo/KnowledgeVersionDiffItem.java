package com.workpilot.pojo.vo;

public record KnowledgeVersionDiffItem(
        String changeType,
        String key,
        Integer baseChunkIndex,
        Integer targetChunkIndex,
        String chunkType,
        String sectionTitle,
        String headingPath,
        Integer baseCharCount,
        Integer targetCharCount,
        String basePreview,
        String targetPreview
) {
}
