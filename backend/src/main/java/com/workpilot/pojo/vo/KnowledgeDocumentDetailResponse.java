package com.workpilot.pojo.vo;

import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;

import java.util.List;

public record KnowledgeDocumentDetailResponse(
        KnowledgeDocument document,
        List<KnowledgeDocumentVersion> versions
) {
}
