package com.workpilot.module.audit;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class AuditLogService {
    public static final String SYSTEM_ACTOR = "system";

    private final AuditLogMapper auditLogMapper;

    public AuditLogService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    public void record(String action, String resourceType, String resourceId, String description) {
        auditLogMapper.insert(new AuditLogInsertParam(
                SYSTEM_ACTOR,
                action,
                resourceType,
                resourceId,
                description
        ));
    }

    public List<AuditLog> findRecent(int limit) {
        int normalizedLimit = Math.max(1, Math.min(limit, 100));
        return auditLogMapper.findRecent(normalizedLimit);
    }
}
