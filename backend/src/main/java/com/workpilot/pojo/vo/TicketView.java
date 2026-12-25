package com.workpilot.pojo.vo;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.LocalDateTime;

/** 网页可见的工单信息和当前用户对该工单的操作权限，不暴露内部用户 ID。 */
public record TicketView(
        Long id,
        String title,
        String description,
        String priority,
        String status,
        String assignee,
        String assigneeDisplayName,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        Long handlingDeptId,
        String handlingDeptName,
        boolean canChangeStatus,
        boolean canAssign,
        @JsonIgnore Long assigneeId,
        long version
) {
    /** 无入参。返回处理人的当前姓名；旧工单只有账号时返回原值，未指派时返回 null。 */
    public String assigneeLabel() {
        // 没有关联用户 ID 的历史记录只展示原值，不按同名账号猜测身份。
        return assigneeDisplayName != null ? assigneeDisplayName : assignee;
    }
}
