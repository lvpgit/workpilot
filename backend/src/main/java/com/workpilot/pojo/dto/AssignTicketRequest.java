package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

/** 网页指派时提交目标账号和看到的工单版本，处理人姓名及部门均由后端查询。 */
public record AssignTicketRequest(
        @NotNull(message = "请选择处理人") @Positive(message = "处理人编号无效") Long assigneeId,
        @NotNull(message = "请提供工单版本") @PositiveOrZero(message = "工单版本不能为负数") Long version
) {}
