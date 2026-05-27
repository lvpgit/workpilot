package com.workpilot.module.audit;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.pojo.entity.AuditLog;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.AuditLogService;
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
        auditLogService.findRecent(500);

        verify(auditLogMapper).findRecent(100);
    }

    @Test
    void recordUsesSessionUsernameAsActor() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                RoleInterceptor.CURRENT_SESSION_ATTRIBUTE,
                new AuthSession("session-1", "operator", "Operator", "OPERATOR")
        );
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        auditLogService.record("TICKET_CREATED", "TICKET", "12", "Created ticket");

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper).insert(captor.capture());
        assertThat(captor.getValue().getActor()).isEqualTo("operator");
    }
}
