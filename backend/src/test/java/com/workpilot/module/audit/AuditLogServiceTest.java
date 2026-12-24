package com.workpilot.module.audit;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.pojo.entity.AuditLog;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AuditLogServiceTest {
    @Mock
    private AuditLogMapper auditLogMapper;

    @InjectMocks
    private AuditLogService auditLogService;

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void findRecentClampsLimitToAllowedRange() {
        auditLogService.findRecent(500, 12L);

        verify(auditLogMapper).findRecent(100, 12L);
    }

    @Test
    void recordUsesSessionUsernameAsActor() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                RoleInterceptor.CURRENT_SESSION_ATTRIBUTE,
                new AuthSession("session-1", 7L, "operator", "Operator", null, java.util.List.of("OPERATOR"))
        );
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        auditLogService.record("工单创建", "工单", "12", "创建工单");

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper).insert(captor.capture());
        assertThat(captor.getValue().getActor()).isEqualTo("operator");
        assertThat(captor.getValue().getActorUserId()).isEqualTo(7L);
        assertThat(captor.getValue().getSource()).isEqualTo("WEB");
        assertThat(captor.getValue().getRunId()).isNull();
    }

    /** 非请求线程的审批按明确的发起人记账，不复制异常消息。无参数和返回值。 */
    @Test
    void backgroundFailureUsesTrustedIdentityAndSafeReason() {
        var actor = new AuditActor(7L, "operator", 12L);
        auditLogService.recordTicketFailure(actor, "工单创建", null, new IllegalStateException("敏感异常内容"));
        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper).insert(captor.capture());
        AuditLog log = captor.getValue();
        assertThat(log.getActor()).isEqualTo("operator");
        assertThat(log.getActorUserId()).isEqualTo(7L);
        assertThat(log.getRunId()).isEqualTo(12L);
        assertThat(log.getSource()).isEqualTo("AGENT");
        assertThat(log.getResult()).isEqualTo("FAILED");
        assertThat(log.getDescription()).doesNotContain("敏感异常内容");
    }
}
