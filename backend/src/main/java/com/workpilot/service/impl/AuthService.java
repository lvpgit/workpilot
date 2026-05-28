package com.workpilot.service.impl;

import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.entity.CurrentUser;
import com.workpilot.pojo.dto.LoginRequest;
import com.workpilot.pojo.vo.LoginResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

@Service
public class AuthService {
    private final UserMapper userMapper;
    private final SessionService sessionService;

    public AuthService(UserMapper userMapper, SessionService sessionService) {
        this.userMapper = userMapper;
        this.sessionService = sessionService;
    }

    public LoginResponse login(LoginRequest request) {
        CurrentUser user = userMapper.findByUsername(request.username());
        if (user == null || !user.getPassword().equals(request.password())) {
            throw new ResponseStatusException(UNAUTHORIZED, "用户名或密码错误");
        }

        //登录成功，创建session并存入redis
        AuthSession session = sessionService.createSession(user);
        return new LoginResponse(
                session.sessionId(),
                session.username(),
                session.displayName(),
                session.roleCode()
        );
    }
}
