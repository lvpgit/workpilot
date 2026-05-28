package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateKnowledgeDocumentRequest(
        @NotBlank(message = "知识文档标题不能为空") String title,
        @NotBlank(message = "知识文档分类不能为空") String category,
        @NotBlank(message = "知识文档内容类型不能为空") String contentType
) {
}
