package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.CurrentUserResponse;
import com.workpilot.service.impl.AuthService;
import com.workpilot.pojo.dto.LoginRequest;
import com.workpilot.pojo.vo.LoginResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 提供账号登录和当前登录用户查询接口。 */
@RestController
@RequestMapping("/auth")
public class AuthController {
    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(request));
    }

    /**
     * 查询当前用户，不接受客户端指定的用户 ID。
     * @param session 拦截器根据 X-Session-Id 恢复的登录身份
     * @return 用户资料、有效部门 ID、角色列表和权限码
     */
    @GetMapping("/me")
    public ApiResponse<CurrentUserResponse> me(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session
    ) {
        return ApiResponse.ok(authService.currentUser(session));
    }
}
