package com.workpilot.common;

import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.SessionService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoleInterceptorTest {
    private final SessionService sessionService = mock(SessionService.class);
    private final RoleInterceptor interceptor = new RoleInterceptor(sessionService);

    @Test
    void allowsRoleListedOnMethodAnnotation() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Session-Id", "admin-session");
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionService.findBySessionId("admin-session")).thenReturn(Optional.of(session("ADMIN")));

        boolean allowed = interceptor.preHandle(request, response, handler("adminOnly"));

        assertThat(allowed).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(request.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE)).isInstanceOf(AuthSession.class);
    }

    @Test
    void deniesRoleNotListedOnMethodAnnotation() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Session-Id", "viewer-session");
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionService.findBySessionId("viewer-session")).thenReturn(Optional.of(session("VIEWER")));

        boolean allowed = interceptor.preHandle(request, response, handler("adminOnly"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("权限不足");
    }

    @Test
    void rejectsMissingSessionForProtectedMethod() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionService.findBySessionId(null)).thenReturn(Optional.empty());

        boolean allowed = interceptor.preHandle(request, response, handler("adminOnly"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("登录已过期");
    }

    @Test
    void fallsBackToClassLevelAnnotation() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Session-Id", "viewer-session");
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionService.findBySessionId("viewer-session")).thenReturn(Optional.of(session("VIEWER")));

        boolean allowed = interceptor.preHandle(request, response, handler("classLevelOnly"));

        assertThat(allowed).isTrue();
    }

    /** 任一当前角色命中即可，不应只比较用于展示的第一个角色。 */
    @Test
    void allowsSecondaryRole() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Session-Id", "multiple");
        when(sessionService.findBySessionId("multiple")).thenReturn(Optional.of(session("ADMIN", "VIEWER")));
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler("classLevelOnly"))).isTrue();
    }

    /**
     * 构造当前请求的测试身份。
     * @param roles 该用户持有的角色
     * @return 测试会话
     */
    private AuthSession session(String... roles) {
        return new AuthSession("session-1", 7L, "user", "User", null, List.of(roles));
    }

    private HandlerMethod handler(String methodName) throws NoSuchMethodException {
        Method method = ProtectedController.class.getDeclaredMethod(methodName);
        return new HandlerMethod(new ProtectedController(), method);
    }

    @RequireRole({"VIEWER"})
    private static class ProtectedController {
        @RequireRole({"ADMIN"})
        void adminOnly() {
        }

        void classLevelOnly() {
        }
    }
}
