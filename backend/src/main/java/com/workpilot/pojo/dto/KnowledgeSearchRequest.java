package com.workpilot.pojo.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record KnowledgeSearchRequest(
        @NotBlank(message = "检索问题不能为空")
        String query,

        @Min(value = 1, message = "检索数量不能小于 1")
        @Max(value = 20, message = "检索数量不能大于 20")
        Integer limit
) {
}
