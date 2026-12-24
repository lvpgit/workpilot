package com.workpilot.module.agent;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.controller.AgentRunController;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentRunService;
import com.workpilot.service.impl.AgentChatAttachmentService;
import com.workpilot.service.impl.AgentAttachmentKnowledgeImportService;
import com.workpilot.service.impl.AgentAttachmentPersistenceService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.parser.DocumentParserService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AgentRunController 单元测试：验证当前登录用户会传递给异步 run 服务。 */
class AgentRunControllerTest {
    private final AgentRunService agentRunService = mock(AgentRunService.class);
    private final AgentChatAttachmentService attachmentService = mock(AgentChatAttachmentService.class);
    private final AgentRunController controller = new AgentRunController(
            agentRunService, attachmentService, mock(ObjectStorageService.class), mock(DocumentParserService.class),
            mock(AgentAttachmentPersistenceService.class), mock(AgentAttachmentKnowledgeImportService.class));

    @Test
    void submitUsesCurrentSessionUsername() {
        AgentChatRequest request = new AgentChatRequest("conv-001", "hello");
        MockHttpServletRequest httpRequest = requestWithSession("operator");
        AgentRunSubmitResponse response = new AgentRunSubmitResponse(12L, "conv-001", "PENDING", "token-1");
        when(agentRunService.submitRun(request, (AuthSession) httpRequest.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE))).thenReturn(response);

        AgentRunSubmitResponse result = controller.submit(request, httpRequest).data();

        assertThat(result.runId()).isEqualTo(12L);
        assertThat(result.sseToken()).isEqualTo("token-1");
        verify(agentRunService).submitRun(request, (AuthSession) httpRequest.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE));
    }

    @Test
    void getStatusUsesCurrentSessionUsername() {
        MockHttpServletRequest httpRequest = requestWithSession("operator");
        AgentRunStatusResponse response = new AgentRunStatusResponse(
                12L,
                "conv-001",
                "COMPLETED",
                "Done",
                List.of("step-1"),
                List.of(),
                List.of(),
                false,
                null,
                LocalDateTime.now(),
                LocalDateTime.now(),
                LocalDateTime.now(),
                LocalDateTime.now()
        );
        when(agentRunService.getRunStatus(12L, "operator")).thenReturn(response);

        AgentRunStatusResponse result = controller.getStatus(12L, httpRequest).data();

        assertThat(result.answer()).isEqualTo("Done");
        verify(agentRunService).getRunStatus(12L, "operator");
    }

    @Test
    void getEventsUsesSseTokenWithoutSessionLookup() {
        SseEmitter emitter = new SseEmitter();
        when(agentRunService.openRunEvents(12L, "token-1")).thenReturn(emitter);

        SseEmitter result = controller.getEvents(12L, "token-1");

        assertThat(result).isSameAs(emitter);
        verify(agentRunService).openRunEvents(12L, "token-1");
    }

    private MockHttpServletRequest requestWithSession(String username) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                RoleInterceptor.CURRENT_SESSION_ATTRIBUTE,
                new AuthSession("session-1", 7L, username, username, null, List.of("OPERATOR"))
        );
        return request;
    }
}
