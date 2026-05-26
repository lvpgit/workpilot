package com.workpilot.module.knowledge;

import java.time.LocalDateTime;

public record KnowledgeDocument(
        Long id,
        String title,
        String category,
        String contentType,
        String status,
        LocalDateTime createdAt
) {
}

