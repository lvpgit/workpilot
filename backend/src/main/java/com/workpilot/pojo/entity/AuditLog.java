package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 一次独立的操作或人工决定。历史日志允许缺少结构化字段。 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class AuditLog {
    private Long id;
    private String actor;
    private String actorDisplayName;
    private Long actorUserId;
    private String source;
    private Long runId;
    private String decision;
    private String result;
    private String action;
    private String resourceType;
    private String resourceId;
    private String description;
    private LocalDateTime createdAt;
}
