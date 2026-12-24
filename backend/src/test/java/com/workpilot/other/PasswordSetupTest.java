package com.workpilot.other;

import com.workpilot.config.PasswordConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.Console;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 用模拟终端验证新账号初始化、旧密码迁移和重复执行行为。 */
class PasswordSetupTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Console console = mock(Console.class);
    private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

    /** 只更新已确认的新密码和旧明文，跳过空输入与已有哈希。 */
    @Test
    void hashesInitialAndLegacyPasswordsOnce() {
        when(jdbc.queryForObject(contains("workpilot_schema_migrations"), eq(Integer.class))).thenReturn(1);
        when(jdbc.queryForList(contains("FROM users"))).thenReturn(List.of(
                Map.of("id", 1L, "username", "admin", "password", ""),
                Map.of("id", 2L, "username", "operator", "password", "old-value"),
                Map.of("id", 3L, "username", "viewer", "password", ""),
                Map.of("id", 4L, "username", "other", "password", encoder.encode("already-set"))));
        when(console.readPassword(anyString(), any(Object[].class)))
                .thenReturn("initial-value".toCharArray(), "initial-value".toCharArray(), new char[0]);
        when(jdbc.update(anyString(), anyString(), any(Long.class))).thenReturn(1);

        assertThat(PasswordSetup.migrate(jdbc, encoder, console)).isEqualTo(2);
        var hash = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(anyString(), hash.capture(), eq(1L));
        assertThat(encoder.matches("initial-value", hash.getValue())).isTrue();
        verify(jdbc).update(anyString(), hash.capture(), eq(2L));
        assertThat(encoder.matches("old-value", hash.getValue())).isTrue();
    }

    /** 两次输入不同时中断初始化，使外层事务回滚。 */
    @Test
    void rejectsMismatchedConfirmation() {
        when(jdbc.queryForObject(contains("workpilot_schema_migrations"), eq(Integer.class))).thenReturn(1);
        when(jdbc.queryForList(contains("FROM users"))).thenReturn(List.of(
                Map.of("id", 1L, "username", "admin", "password", "")));
        when(console.readPassword(anyString(), any(Object[].class)))
                .thenReturn("initial-value".toCharArray(), "different-value".toCharArray());

        assertThatThrownBy(() -> PasswordSetup.migrate(jdbc, encoder, console))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("两次密码不一致");
    }
}
