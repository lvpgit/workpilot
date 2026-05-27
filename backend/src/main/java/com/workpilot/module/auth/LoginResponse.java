package com.workpilot.module.auth;

public record LoginResponse(
        String sessionId,
        String username,
        String displayName,
        String roleCode
) {
}
