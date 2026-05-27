package com.workpilot.module.audit;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.module.auth.AuthSession;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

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
                currentActor(),
                action,
                resourceType,
                resourceId,
                description
        ));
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

    public List<AuditLog> findRecent(int limit) {
        int normalizedLimit = Math.max(1, Math.min(limit, 100));
        return auditLogMapper.findRecent(normalizedLimit);
    }
}
