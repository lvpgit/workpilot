package com.workpilot.module.auth;

public record LoginResponse(
        String username,
        String displayName,
        String roleCode
) {
}
