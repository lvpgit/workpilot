package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/** 网页可见的工单信息和当前用户对该工单的状态修改权限，不暴露内部用户 ID。 */
public record TicketView(
        Long id,
        String title,
        String description,
        String priority,
        String status,
        String assignee,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        Long handlingDeptId,
        String handlingDeptName,
        boolean canChangeStatus
) {
}
