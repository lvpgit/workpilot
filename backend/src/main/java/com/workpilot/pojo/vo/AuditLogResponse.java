package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

public record AuditLogResponse(
        Long id,
        String actor,
        String action,
        String resourceType,
        String resourceId,
        String description,
        LocalDateTime createdAt
) {
}
