package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.entity.CurrentUser;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
public class SessionService {
    private static final String SESSION_KEY_PREFIX = "workpilot:session:";
    private static final Duration SESSION_TTL = Duration.ofHours(8); // 8 小时

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public SessionService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public AuthSession createSession(CurrentUser user) {
        //key和value
        String sessionId = UUID.randomUUID().toString();
        AuthSession session = new AuthSession(
                sessionId,
                user.getUsername(),
                user.getDisplayName(),
                user.getRoleCode()
        );

        redisTemplate.opsForValue().set(sessionKey(sessionId), writeSession(session), SESSION_TTL);
        return session;
    }

    public Optional<AuthSession> findBySessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }

        String value = redisTemplate.opsForValue().get(sessionKey(sessionId.trim()));
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }

        return Optional.of(readSession(value));
    }

    /**
     * 构造session key
     *
     * @param sessionId
     * @return
     */
    private String sessionKey(String sessionId) {
        return SESSION_KEY_PREFIX + sessionId;
    }

    /**
     * 构造session value
     *
     * @param session
     * @return
     */
    private String writeSession(AuthSession session) {
        try {
            return objectMapper.writeValueAsString(session);  // 序列化AuthSession对象为JSON字符串
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化登录会话失败", e);
        }
    }

    /**
     * 读取session value
     *
     */
    private AuthSession readSession(String value) {
        try {
            return objectMapper.readValue(value, AuthSession.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("反序列化登录会话失败", e);
        }
    }
}
