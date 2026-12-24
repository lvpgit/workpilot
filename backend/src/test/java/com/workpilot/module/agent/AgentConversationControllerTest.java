package com.workpilot.module.agent;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.controller.AgentConversationController;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.pojo.vo.AgentConversationResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentConversationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentConversationControllerTest {
    private final AgentConversationService conversationService = mock(AgentConversationService.class);
    private final AgentConversationController controller = new AgentConversationController(conversationService);

    @Test
    void createUsesCurrentSessionUsername() {
        MockHttpServletRequest request = requestWithSession("operator");
        AgentConversation conversation = conversation("conversation-1", "operator");
        when(conversationService.createConversation("operator")).thenReturn(conversation);

        AgentConversationResponse response = controller.create(request).data();

        assertThat(response.conversationId()).isEqualTo("conversation-1");
        assertThat(response.status()).isEqualTo("ACTIVE");
        verify(conversationService).createConversation("operator");
    }

    @Test
    void listUsesCurrentSessionUsername() {
        MockHttpServletRequest request = requestWithSession("operator");
        when(conversationService.listActiveConversations("operator"))
                .thenReturn(List.of(conversation("conversation-1", "operator")));

        List<AgentConversationResponse> response = controller.list(request).data();

        assertThat(response).hasSize(1);
        assertThat(response.getFirst().conversationId()).isEqualTo("conversation-1");
        verify(conversationService).listActiveConversations("operator");
    }

    @Test
    void deleteUsesCurrentSessionUsername() {
        MockHttpServletRequest request = requestWithSession("operator");

        Boolean deleted = controller.delete("conversation-1", request).data().get("deleted");

        assertThat(deleted).isTrue();
        verify(conversationService).deleteConversation("conversation-1", "operator");
    }

    private MockHttpServletRequest requestWithSession(String username) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                RoleInterceptor.CURRENT_SESSION_ATTRIBUTE,
                new AuthSession("session-1", 7L, username, username, null, List.of("OPERATOR"))
        );
        return request;
    }

    private AgentConversation conversation(String conversationId, String ownerUsername) {
        return AgentConversation.builder()
                .conversationId(conversationId)
                .ownerUsername(ownerUsername)
                .status("ACTIVE")
                .build();
    }
}
