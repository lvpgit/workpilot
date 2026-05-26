package com.workpilot.module.ticket;

import java.time.LocalDateTime;

public record Ticket(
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

