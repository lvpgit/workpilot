package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

/** 工单创建参数；省略负责部门时默认使用登录用户的有效部门。 */
public record CreateTicketRequest(
        @NotBlank(message = "工单标题不能为空") String title,
        @NotBlank(message = "工单描述不能为空") String description,
        @NotBlank(message = "工单优先级不能为空") String priority,
        Long handlingDeptId
) {
}
