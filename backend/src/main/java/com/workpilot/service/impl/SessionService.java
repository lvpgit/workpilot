package com.workpilot.service.impl;

import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.entity.CurrentUser;
import com.workpilot.pojo.vo.AuthSession;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** 在 Redis 保存会话与用户 ID 的映射，每次请求重新核对账号和角色。 */
@Service
@RequiredArgsConstructor
public class SessionService {
    private static final String SESSION_KEY_PREFIX = "workpilot:session:";
    private static final Duration SESSION_TTL = Duration.ofHours(8);

    private final StringRedisTemplate redisTemplate;
    private final UserMapper userMapper;

    /**
     * 登录成功后创建会话，Redis 只保存用户 ID。
     * @param user 已通过密码和账号状态校验的用户
     * @return 本次登录的会话信息
     */
    public AuthSession createSession(CurrentUser user) {
        String sessionId = UUID.randomUUID().toString();
        AuthSession session = buildSession(sessionId, user);
        redisTemplate.opsForValue().set(SESSION_KEY_PREFIX + sessionId, user.getId().toString(), SESSION_TTL);
        return session;
    }

    /**
     * 按用户 ID 恢复登录身份，不复用旧版 JSON 中的角色。
     * @param sessionId 请求头携带的会话标识
     * @return 有效会话；过期、格式错误、账号已删除或停用时返回空
     */
    public Optional<AuthSession> findBySessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        String id = sessionId.trim();
        String key = SESSION_KEY_PREFIX + id;
        String value = redisTemplate.opsForValue().get(key);
        if (value == null) {
            return Optional.empty();
        }

        long userId;
        try {
            userId = Long.parseLong(value);
        } catch (NumberFormatException invalidSession) {
            redisTemplate.delete(key);
            return Optional.empty();
        }

        CurrentUser user = userMapper.findById(userId);
        if (user == null || !user.isEnabled()) {
            redisTemplate.delete(key);
            return Optional.empty();
        }
        return Optional.of(buildSession(id, user));
    }

    /**
     * 组装当前请求的用户身份和实时角色，不携带密码。
     * @param sessionId 会话标识
     * @param user 启用中的账号
     * @return 可供拦截器和业务接口使用的身份
     */
    private AuthSession buildSession(String sessionId, CurrentUser user) {
        return new AuthSession(sessionId, user.getId(), user.getUsername(), user.getDisplayName(),
                user.getDepartmentId(), userMapper.findRoleCodes(user.getId()));
    }
}
