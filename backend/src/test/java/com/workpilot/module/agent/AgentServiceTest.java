package com.workpilot.module.agent;

import com.workpilot.config.RagProperties;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.impl.AgentClient;
import com.workpilot.service.impl.AgentService;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.KnowledgeSearchService;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** AgentService 单元测试：用 mock 隔离外部依赖，仅验证业务行为。 */
@ExtendWith(MockitoExtension.class) // 启用 Mockito 扩展，不启动 Spring 容器
class AgentServiceTest {
    @Mock
    private AgentClient agentClient; // 模拟 AI 客户端调用

    @Mock
    private AgentRunMapper agentRunMapper; // 模拟持久化写入

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private KnowledgeSearchService knowledgeSearchService;

    @Test
    void chatPersistsAgentRunAndReturnsResponse() {
        AgentService agentService = buildService("backend");
        // Given: 准备请求、下游响应与 mock 行为
        AgentChatRequest request = new AgentChatRequest("conv-001", "Payment failures increased");
        AgentChatResponse response = new AgentChatResponse(
                "conv-001",
                "Create a high priority ticket.",
                List.of("classify intent", "suggest ticket escalation"),
                List.of("mock://knowledge/payment-troubleshooting"),
                true
        );
        KnowledgeSearchResult searchResult = new KnowledgeSearchResult(
                1L,
                "支付排障手册",
                "payment.md",
                10L,
                0,
                "Payment troubleshooting",
                23,
                0.91
        );
        when(knowledgeSearchService.search("Payment failures increased")).thenReturn(List.of(searchResult));
        when(agentClient.chat(request, List.of(searchResult))).thenReturn(response);
        doAnswer(invocation -> {
            AgentRun param = invocation.getArgument(0);
            param.setId(7L);
            return null;
        }).when(agentRunMapper).insert(any(AgentRun.class));

        // When: 调用被测方法
        AgentChatResponse result = agentService.chat(request);

        // Then: 校验落库参数与返回值
        ArgumentCaptor<AgentRun> captor = ArgumentCaptor.forClass(AgentRun.class);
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
        assertThat(result.citations().getFirst()).startsWith("knowledge://document/1/chunk/10?score=0.9100");
        assertThat(result.citations().getFirst()).contains("title=%E6%94%AF%E4%BB%98%E6%8E%92%E9%9A%9C%E6%89%8B%E5%86%8C");
        assertThat(result.citations().getFirst()).contains("fileName=payment.md");
    }

    @Test
    void chatDelegatesKnowledgeSearchToAiServiceWhenConfigured() {
        AgentService agentService = buildService("ai-service");
        AgentChatRequest request = new AgentChatRequest("conv-002", "Payment failures increased");
        AgentChatResponse response = new AgentChatResponse(
                "conv-002",
                "Check the payment gateway timeout logs.",
                List.of("retrieve knowledge candidates"),
                List.of("knowledge://document/1/chunk/10?score=0.9100"),
                true
        );
        when(agentClient.chat(request, List.of())).thenReturn(response);
        doAnswer(invocation -> {
            AgentRun param = invocation.getArgument(0);
            param.setId(8L);
            return null;
        }).when(agentRunMapper).insert(any(AgentRun.class));

        AgentChatResponse result = agentService.chat(request);

        verifyNoInteractions(knowledgeSearchService);
        verify(agentClient).chat(request, List.of());
        assertThat(result.citations()).containsExactly("knowledge://document/1/chunk/10?score=0.9100");
    }

    private AgentService buildService(String searchLocation) {
        return new AgentService(
                agentClient,
                agentRunMapper,
                auditLogService,
                knowledgeSearchService,
                new RagProperties(searchLocation)
        );
    }
}
