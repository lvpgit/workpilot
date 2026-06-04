package com.workpilot.common;

import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.Arrays;

@Component
@Slf4j
public class RoleInterceptor implements HandlerInterceptor {
    public static final String CURRENT_SESSION_ATTRIBUTE = "workpilot.currentSession";

    private final SessionService sessionService;

    public RoleInterceptor(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        log.info("进入拦截器，检查权限：{}", request.getRequestURI());
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        //通过sessionid可以获取当前用户角色（存在redis中），每个用户的sessionid不同，且每次登录都会更新sessionid
        AuthSession session = sessionService.findBySessionId(request.getHeader("X-Session-Id")).orElse(null);
        if (session != null) {
            request.setAttribute(CURRENT_SESSION_ATTRIBUTE, session);
        }

        // 检查权限, 如果没有权限则返回403
        RequireRole requireRole = handlerMethod.getMethodAnnotation(RequireRole.class);
        if (requireRole == null) {
            requireRole = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
        }

        if (requireRole == null) {
            return true;
        }

        if (session == null) {
            writeUnauthorized(response);
            return false;
        }

        boolean allowed = Arrays.asList(requireRole.value()).contains(session.roleCode().trim().toUpperCase());
        if (!allowed) {
            writeForbidden(response);
            return false;
        }

        return true;
    }

    private void writeForbidden(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("""
                {"success":false,"data":null,"message":"权限不足，无法访问该资源"}
                """);
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("""
                {"success":false,"data":null,"message":"登录已过期，请重新登录"}
                """);
    }
}
