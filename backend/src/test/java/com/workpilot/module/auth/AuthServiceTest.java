package com.workpilot.module.auth;

import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.dto.LoginRequest;
import com.workpilot.pojo.entity.CurrentUser;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.LoginResponse;
import com.workpilot.service.impl.AuthService;
import com.workpilot.service.impl.SessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {
    @Mock
    private UserMapper userMapper;

    @Mock
    private SessionService sessionService;

    @InjectMocks
    private AuthService authService;

    @Test
    void loginReturnsCurrentUserWhenPasswordMatches() {
        CurrentUser user = CurrentUser.builder()
                .username("admin")
                .password("mock-login-password")
                .displayName("System Admin")
                .roleCode("ADMIN")
                .build();
        when(userMapper.findByUsername("admin")).thenReturn(user);
        when(sessionService.createSession(user)).thenReturn(new AuthSession(
                "session-1",
                "admin",
                "System Admin",
                "ADMIN"
        ));

        LoginResponse response = authService.login(new LoginRequest("admin", "mock-login-password"));

        assertThat(response.sessionId()).isEqualTo("session-1");
        assertThat(response.username()).isEqualTo("admin");
        assertThat(response.displayName()).isEqualTo("System Admin");
        assertThat(response.roleCode()).isEqualTo("ADMIN");
    }

    @Test
    void loginRejectsInvalidPassword() {
        CurrentUser user = CurrentUser.builder()
                .username("admin")
                .password("mock-login-password")
                .displayName("System Admin")
                .roleCode("ADMIN")
                .build();
        when(userMapper.findByUsername("admin")).thenReturn(user);

        assertThatThrownBy(() -> authService.login(new LoginRequest("admin", "wrong")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401 UNAUTHORIZED");
    }
}
