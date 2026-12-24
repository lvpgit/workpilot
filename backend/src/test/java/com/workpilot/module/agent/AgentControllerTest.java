package com.workpilot.module.agent;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.controller.AgentController;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentControllerTest {
    private final AgentService agentService = mock(AgentService.class);
    private final AgentController controller = new AgentController(agentService);

    @Test
    void chatPassesCurrentSessionUsernameToService() {
        AgentChatRequest request = new AgentChatRequest("conv-001", "hello");
        MockHttpServletRequest httpRequest = requestWithSession("operator");
        AgentChatResponse response = new AgentChatResponse(
                "conv-001",
                "hello",
                List.of("respond"),
                List.of(),
                false
        );
        when(agentService.chat(request, (AuthSession) httpRequest.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE))).thenReturn(response);

        AgentChatResponse result = controller.chat(request, httpRequest).data();

        assertThat(result.answer()).isEqualTo("hello");
        verify(agentService).chat(request, (AuthSession) httpRequest.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE));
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
