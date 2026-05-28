package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

public record UpdateTicketStatusRequest(
        @NotBlank(message = "工单状态不能为空") String status
) {
}
