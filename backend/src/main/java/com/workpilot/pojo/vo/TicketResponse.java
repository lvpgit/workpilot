package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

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
}

