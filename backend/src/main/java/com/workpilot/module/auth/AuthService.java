package com.workpilot.module.auth;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

@Service
public class AuthService {
    private final UserMapper userMapper;

    public AuthService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    public LoginResponse login(LoginRequest request) {
        CurrentUser user = userMapper.findByUsername(request.username());
        if (user == null || !user.getPassword().equals(request.password())) {
            throw new ResponseStatusException(UNAUTHORIZED, "用户名或密码错误");
        }
        return new LoginResponse(user.getUsername(), user.getDisplayName(), user.getRoleCode());
    }
}
