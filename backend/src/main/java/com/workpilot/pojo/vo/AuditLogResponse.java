package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/** 审计页展示的身份、审批和操作结果，不返回工具参数或凭据。 */
public record AuditLogResponse(
        Long id,
        String actor,
        String actorDisplayName,
        Long actorUserId,
        String source,
        Long runId,
        String decision,
        String result,
        String action,
        String resourceType,
        String resourceId,
        String description,
        LocalDateTime createdAt
) {
}
