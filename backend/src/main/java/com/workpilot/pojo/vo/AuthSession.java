package com.workpilot.pojo.vo;

public record AuthSession(
        String sessionId,
        String username,
        String displayName,
        String roleCode
) {
}
