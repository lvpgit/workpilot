package com.workpilot.common;

import com.workpilot.module.auth.AuthSession;
import com.workpilot.module.auth.SessionService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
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

    private AuthSession session(String roleCode) {
        return new AuthSession("session-1", "user", "User", roleCode);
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
