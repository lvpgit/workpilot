package com.workpilot.module.auth;

public record AuthSession(
        String sessionId,
        String username,
        String displayName,
        String roleCode
) {
}
