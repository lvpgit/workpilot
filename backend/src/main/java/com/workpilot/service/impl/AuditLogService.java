package com.workpilot.service.impl;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.pojo.entity.AuditLog;
import com.workpilot.pojo.vo.AuditLogResponse;
import com.workpilot.pojo.vo.AuthSession;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.List;

@Service
public class AuditLogService {
    public static final String SYSTEM_ACTOR = "system";

    private final AuditLogMapper auditLogMapper;

    public AuditLogService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    public void record(String action, String resourceType, String resourceId, String description) {

        auditLogMapper.insert(AuditLog.
                builder().
                actor(currentActor()).
                action(action).
                resourceType(resourceType).
                resourceId(resourceId).
                description(description).
                build());
    }

    private String currentActor() {
        // 从请求头中获取当前用户名
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            Object session = request.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE);
            if (session instanceof AuthSession authSession && !authSession.username().isBlank()) {
                return authSession.username();
            }
        }
        return SYSTEM_ACTOR;
    }

    public List<AuditLogResponse> findRecent(int limit) {
        int normalizedLimit = Math.max(1, Math.min(limit, 100));

        List<AuditLog> recent = auditLogMapper.findRecent(normalizedLimit);
        ArrayList<AuditLogResponse> auditLogResponses = new ArrayList<>();
        for (AuditLog auditLog : recent) {
            auditLogResponses.add(new AuditLogResponse(
                    auditLog.getId(),
                    auditLog.getActor(),
                    auditLog.getAction(),
                    auditLog.getResourceType(),
                    auditLog.getResourceId(),
                    auditLog.getDescription(),
                    auditLog.getCreatedAt()));
        }
        return auditLogResponses;
    }
}
