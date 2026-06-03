package com.workpilot.module.agent;

import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.service.impl.AgentClient;
import com.workpilot.service.impl.AgentService;
import com.workpilot.service.impl.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AgentService 单元测试：用 mock 隔离外部依赖，仅验证业务行为。 */
@ExtendWith(MockitoExtension.class)
class AgentServiceTest {
    @Mock
    private AgentClient agentClient;

    @Mock
    private AgentRunMapper agentRunMapper;

    @Mock
    private AuditLogService auditLogService;

    @Test
    void chatPersistsAgentRunAndReturnsAiServiceResponse() {
        AgentService agentService = new AgentService(
                agentClient,
                agentRunMapper,
                auditLogService
        );
        AgentChatRequest request = new AgentChatRequest("conv-001", "Payment failures increased");
        AgentChatResponse response = new AgentChatResponse(
                "conv-001",
                "Create a high priority ticket.",
                List.of("classify intent", "suggest ticket escalation"),
                List.of("knowledge://document/1/chunk/10?score=0.9100"),
                true
        );
        when(agentClient.chat(request)).thenReturn(response);
        doAnswer(invocation -> {
            AgentRun param = invocation.getArgument(0);
            param.setId(7L);
            return null;
        }).when(agentRunMapper).insert(any(AgentRun.class));

        AgentChatResponse result = agentService.chat(request);

        ArgumentCaptor<AgentRun> captor = ArgumentCaptor.forClass(AgentRun.class);
        verify(agentClient).chat(request);
        verify(agentRunMapper).insert(captor.capture());
        AgentRun persisted = captor.getValue();
        assertThat(persisted.getConversationId()).isEqualTo("conv-001");
        assertThat(persisted.getUserMessage()).isEqualTo("Payment failures increased");
        assertThat(persisted.getFinalAnswer()).isEqualTo("Create a high priority ticket.");
        assertThat(persisted.getStatus()).isEqualTo("COMPLETED");
        verify(auditLogService).record(
                eq("Agent 对话"),
                eq("Agent 运行记录"),
                eq("7"),
                eq("Agent 对话完成，会话 ID：conv-001")
        );
        assertThat(result.citations()).containsExactly("knowledge://document/1/chunk/10?score=0.9100");
    }
}
