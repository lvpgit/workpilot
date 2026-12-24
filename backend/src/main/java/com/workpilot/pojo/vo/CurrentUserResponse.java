package com.workpilot.pojo.vo;

import java.util.List;

/** 当前登录用户可见的身份和操作权限，不包含密码哈希或会话凭据。 */
public record CurrentUserResponse(
        Long userId,
        String username,
        String displayName,
        Long departmentId,
        List<String> roles,
        List<String> permissions
) {
}
