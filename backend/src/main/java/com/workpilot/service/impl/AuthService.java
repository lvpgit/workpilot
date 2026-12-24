package com.workpilot.service.impl;

import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.dto.LoginRequest;
import com.workpilot.pojo.entity.CurrentUser;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.CurrentUserResponse;
import com.workpilot.pojo.vo.LoginResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/** 校验账号凭据并提供当前登录用户的权限视图。 */
@Service
public class AuthService {
    private final UserMapper userMapper;
    private final SessionService sessionService;
    private final PasswordEncoder passwordEncoder;
    private final String dummyHash;

    /**
     * 为无效账号也准备一次相同开销的密码校验。
     * @param userMapper 账号和权限查询接口
     * @param sessionService 登录会话服务
     * @param passwordEncoder 密码哈希校验器
     */
    public AuthService(UserMapper userMapper, SessionService sessionService, PasswordEncoder passwordEncoder) {
        this.userMapper = userMapper;
        this.sessionService = sessionService;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("invalid-account");
    }

    /**
     * 仅允许已启用且哈希匹配的账号登录，旧明文密码必须先离线迁移。
     * @param request 用户提交的登录凭据
     * @return 新会话标识和前端展示信息
     */
    public LoginResponse login(LoginRequest request) {
        CurrentUser user = userMapper.findByUsername(request.username());
        boolean ready = user != null && user.isEnabled() && user.getPassword() != null
                && user.getPassword().startsWith("$argon2id$");
        boolean matches = passwordEncoder.matches(request.password(), ready ? user.getPassword() : dummyHash);
        if (!ready || !matches) {
            throw new ResponseStatusException(UNAUTHORIZED, "用户名或密码错误");
        }

        AuthSession session = sessionService.createSession(user);
        // 旧前端展示一个角色，服务端校验完整角色列表。
        String roleCode = session.roles().isEmpty() ? "" : session.roles().getFirst();
        return new LoginResponse(session.sessionId(), session.userId(), session.username(),
                session.displayName(), roleCode);
    }

    /**
     * 查询当前请求的身份、角色和操作权限。
     * @param session 拦截器恢复的会话，未登录时为空
     * @return 不含会话标识和密码的用户信息
     */
    public CurrentUserResponse currentUser(AuthSession session) {
        if (session == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "登录已过期，请重新登录");
        }
        return new CurrentUserResponse(session.userId(), session.username(), session.displayName(),
                session.departmentId(), session.roles(), userMapper.findPermissionCodes(session.userId()));
    }
}
