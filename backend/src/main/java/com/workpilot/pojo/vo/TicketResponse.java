package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/** 供 Agent 使用的工单摘要，不向模型传递内部权限字段。 */
public record TicketResponse(
        Long id,
        String title,
        String description,
        String priority,
        String status,
        String assignee,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    /**
     * 将已授权的工单转换为工具响应。
     * @param ticket 当前用户可见的工单
     * @return 处理人以姓名展示的工具响应，不向模型附带内部用户 ID
     */
    public static TicketResponse from(TicketView ticket) {
        return new TicketResponse(ticket.id(), ticket.title(), ticket.description(), ticket.priority(),
                ticket.status(), ticket.assigneeLabel(), ticket.createdAt(), ticket.updatedAt());
    }
}

