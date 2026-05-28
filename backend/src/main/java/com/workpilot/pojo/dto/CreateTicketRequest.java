package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateTicketRequest(
        @NotBlank(message = "工单标题不能为空") String title,
        @NotBlank(message = "工单描述不能为空") String description,
        @NotBlank(message = "工单优先级不能为空") String priority
) {
}
