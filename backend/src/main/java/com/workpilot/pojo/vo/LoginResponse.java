package com.workpilot.pojo.vo;

/** 登录成功后的会话信息。roleCode 仅为兼容原前端，不能作为服务端授权依据。 */
public record LoginResponse(
        String sessionId,
        Long userId,
        String username,
        String displayName,
        String roleCode
) {
}
