package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateKnowledgeDocumentRequest(
        @NotBlank String title,
        @NotBlank String category,
        @NotBlank String contentType
) {
}

