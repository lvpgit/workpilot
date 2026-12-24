package com.workpilot.module.auth;

import com.workpilot.common.GlobalExceptionHandler;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.config.PasswordConfig;
import com.workpilot.controller.AuthController;
import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.dto.LoginRequest;
import com.workpilot.pojo.entity.CurrentUser;
import com.workpilot.service.impl.AuthService;
import com.workpilot.service.impl.SessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 用真实密码编码器和 MVC 拦截器验证登录、权限刷新以及旧会话失效。 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {
    private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();
    @Mock
    private UserMapper users;
    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> values;

    /** 验证旧前端可继续读取单个展示角色，Redis 只写用户 ID。 */
    @Test
    void loginStoresOnlyIdAndKeepsDisplayRole() {
        CurrentUser user = CurrentUser.builder().id(7L).username("alice").enabled(true)
                .displayName("Alice").password(encoder.encode("test-password")).build();
        when(users.findByUsername("alice")).thenReturn(user);
        when(users.findRoleCodes(7L)).thenReturn(List.of("OPERATOR", "VIEWER"));
        when(redis.opsForValue()).thenReturn(values);

        var auth = new AuthService(users, new SessionService(redis, users), encoder);
        var login = auth.login(new LoginRequest("alice", "test-password"));

        assertThat(login.username()).isEqualTo("alice");
        assertThat(login.userId()).isEqualTo(7L);
        assertThat(login.displayName()).isEqualTo("Alice");
        assertThat(login.roleCode()).isEqualTo("OPERATOR");
        verify(values).set("workpilot:session:" + login.sessionId(), "7", Duration.ofHours(8));
    }

    /** 错误密码、旧明文、空凭据、停用及未知账号统一拒绝，不能创建会话。 */
    @Test
    void loginRejectsInvalidCredentials() {
        var auth = new AuthService(users, new SessionService(redis, users), encoder);
        when(users.findByUsername("alice")).thenReturn(
                CurrentUser.builder().enabled(true).password(encoder.encode("another-password")).build(),
                CurrentUser.builder().enabled(true).password("test-password").build(),
                CurrentUser.builder().enabled(true).password("").build(),
                CurrentUser.builder().enabled(false).password(encoder.encode("test-password")).build(),
                null);

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> auth.login(new LoginRequest("alice", "test-password")))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("401 UNAUTHORIZED");
        }
        verifyNoInteractions(redis);
    }

    /** 同一凭据应立即反映角色变更；停用后返回 401 并移除该会话。 */
    @Test
    void currentUserReloadsRolesAndRejectsDisabledAccounts() throws Exception {
        var sessions = new SessionService(redis, users);
        var mvc = MockMvcBuilders.standaloneSetup(new AuthController(new AuthService(users, sessions, encoder)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new RoleInterceptor(sessions)).build();
        var account = CurrentUser.builder().id(7L).username("alice").displayName("Alice")
                .departmentId(2L).enabled(true).build();
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("workpilot:session:s1")).thenReturn("7");
        when(users.findById(7L)).thenReturn(account);
        when(users.findRoleCodes(7L)).thenReturn(List.of("ADMIN", "VIEWER")).thenReturn(List.of());
        when(users.findPermissionCodes(7L)).thenReturn(List.of("ticket:read")).thenReturn(List.of());

        mvc.perform(get("/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/auth/me?userId=99").header("X-Session-Id", "s1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(7))
                .andExpect(jsonPath("$.data.departmentId").value(2))
                .andExpect(jsonPath("$.data.roles[1]").value("VIEWER"))
                .andExpect(jsonPath("$.data.permissions[0]").value("ticket:read"))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.sessionId").doesNotExist());
        mvc.perform(get("/auth/me").header("X-Session-Id", "s1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles").isEmpty())
                .andExpect(jsonPath("$.data.permissions").isEmpty());

        account.setEnabled(false);
        mvc.perform(get("/auth/me").header("X-Session-Id", "s1")).andExpect(status().isUnauthorized());
        verify(redis).delete("workpilot:session:s1");
    }

    /** 旧会话中的角色不可信，必须重新登录获取绑定用户 ID 的会话。 */
    @Test
    void rejectsLegacySession() {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("workpilot:session:old")).thenReturn("{\"roleCode\":\"ADMIN\"}");
        assertThat(new SessionService(redis, users).findBySessionId("old")).isEmpty();
        verify(redis).delete("workpilot:session:old");
        verifyNoInteractions(users);
    }
}
