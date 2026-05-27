package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class AuditLog {
    private Long id;
    private String actor;
    private String action;
    private String resourceType;
    private String resourceId;
    private String description;
    private LocalDateTime createdAt;
}
