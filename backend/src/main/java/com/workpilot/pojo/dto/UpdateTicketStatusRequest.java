package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;

/** 网页提交所见版本；内部工具只提交状态，后端从一次性写许可中补齐审批版本。 */
public record UpdateTicketStatusRequest(
        @NotBlank(message = "工单状态不能为空") String status,
        @PositiveOrZero(message = "工单版本不能为负数") Long version
) {}
