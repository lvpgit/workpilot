package com.workpilot.pojo.vo;

import java.util.List;

public record KnowledgeVersionDiffResponse(
        Long documentId,
        Long baseVersionId,
        Long targetVersionId,
        int baseChunkCount,
        int targetChunkCount,
        int addedCount,
        int removedCount,
        int changedCount,
        int unchangedCount,
        List<KnowledgeVersionDiffItem> items
) {
}
