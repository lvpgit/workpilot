package com.workpilot.pojo.vo;

public record LoginResponse(
        String sessionId,
        String username,
        String displayName,
        String roleCode
) {
}
