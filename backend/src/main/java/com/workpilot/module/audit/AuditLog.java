package com.workpilot.module.audit;

import java.time.LocalDateTime;

public record AuditLog(
        Long id,
        String actor,
        String action,
        String resourceType,
        String resourceId,
        String description,
        LocalDateTime createdAt
) {
}
