package com.workpilot.pojo.vo;

import java.util.List;

/** 本次请求的登录身份和角色快照，只在请求内使用，不把授权结果写回 Redis。 */
public record AuthSession(
        String sessionId,
        Long userId,
        String username,
        String displayName,
        Long departmentId,
        List<String> roles
) {
}
