package com.workpilot.module.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.service.impl.AgentClient;
import com.workpilot.service.impl.AgentConversationService;
import com.workpilot.service.impl.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentConversationServiceTest {
    @Mock
    private AgentConversationMapper conversationMapper;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private AgentClient agentClient;

    @Mock
    private AgentRunMapper agentRunMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void createConversationPersistsActiveConversation() {
        AgentConversationService service = service();
        whenInsertSetsId(11L);

        AgentConversation result = service.createConversation(" operator ");

        ArgumentCaptor<AgentConversation> captor = ArgumentCaptor.forClass(AgentConversation.class);
        verify(conversationMapper).insert(captor.capture());
        AgentConversation persisted = captor.getValue();
        assertThat(persisted.getConversationId()).startsWith("conversation-");
        assertThat(persisted.getOwnerUsername()).isEqualTo("operator");
        assertThat(persisted.getStatus()).isEqualTo("ACTIVE");
        assertThat(result).isSameAs(persisted);
        verify(auditLogService).record(
                eq("创建会话"),
                eq("会话"),
                eq("11"),
                eq("创建 Agent 会话：%s".formatted(persisted.getConversationId()))
        );
    }

    @Test
    void listActiveConversationsDelegatesToMapper() {
        AgentConversationService service = service();
        List<AgentConversation> conversations = List.of(ownedConversation("conv-1", "operator"));
        when(conversationMapper.findActiveByOwner("operator")).thenReturn(conversations);

        assertThat(service.listActiveConversations(" operator ")).isSameAs(conversations);
    }

    @Test
    void requireOwnedActiveConversationReturnsConversationWhenOwnerMatches() {
        AgentConversationService service = service();
        AgentConversation conversation = ownedConversation("conv-1", "operator");
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(conversation);

        assertThat(service.requireOwnedActiveConversation(" conv-1 ", " operator ")).isSameAs(conversation);
    }

    @Test
    void requireOwnedActiveConversationRejectsMissingConversation() {
        AgentConversationService service = service();

        assertThatThrownBy(() -> service.requireOwnedActiveConversation("conv-404", "operator"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("会话不存在或已删除");
    }

    @Test
    void requireOwnedActiveConversationRejectsOtherOwner() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "admin"));

        assertThatThrownBy(() -> service.requireOwnedActiveConversation("conv-1", "operator"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("无权访问该会话");
    }

    @Test
    void touchConversationUpdatesActiveConversation() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "operator"));

        service.touchConversation("conv-1", "operator");

        verify(conversationMapper).touchActive("conv-1", "operator");
    }

    @Test
    void acquireRunLockReturnsLockWhenMapperUpdatesRow() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "operator"));
        when(conversationMapper.acquireRunLock(
                eq("conv-1"),
                eq("operator"),
                any(String.class),
                any(LocalDateTime.class)
        )).thenReturn(1);

        AgentConversationService.AgentRunLock lock = service.acquireRunLock(" conv-1 ", " operator ");

        assertThat(lock.conversationId()).isEqualTo("conv-1");
        assertThat(lock.ownerUsername()).isEqualTo("operator");
        assertThat(lock.token()).isNotBlank();
    }

    @Test
    void acquireRunLockRejectsWhenConversationIsAlreadyRunning() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "operator"));
        when(conversationMapper.acquireRunLock(
                eq("conv-1"),
                eq("operator"),
                any(String.class),
                any(LocalDateTime.class)
        )).thenReturn(0);

        assertThatThrownBy(() -> service.acquireRunLock("conv-1", "operator"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("当前会话正在处理中");
    }

    @Test
    void releaseRunLockDelegatesToMapperWithToken() {
        AgentConversationService service = service();
        AgentConversationService.AgentRunLock lock = new AgentConversationService.AgentRunLock(
                "conv-1",
                "operator",
                "token-1"
        );
        when(conversationMapper.releaseRunLock("conv-1", "operator", "token-1")).thenReturn(1);

        service.releaseRunLock(lock);

        verify(conversationMapper).releaseRunLock("conv-1", "operator", "token-1");
    }

    @Test
    void deleteConversationRejectsActiveRunLock() {
        AgentConversationService service = service();
        AgentConversation conversation = ownedConversation("conv-1", "operator");
        conversation.setRunning(true);
        conversation.setRunLockExpiresAt(LocalDateTime.now().plusMinutes(5));
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(conversation);

        assertThatThrownBy(() -> service.deleteConversation("conv-1", "operator"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("当前会话正在处理中");
    }

    @Test
    void deleteConversationMarksConversationDeletedAndAudits() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "operator"));
        when(agentClient.deleteCheckpoint("conv-1")).thenReturn(true);

        service.deleteConversation("conv-1", "operator");

        verify(conversationMapper).markDeleted("conv-1", "operator");
        verify(agentClient).deleteCheckpoint("conv-1");
        verify(auditLogService).record(
                eq("删除会话"),
                eq("会话"),
                eq("conv-1"),
                eq("删除 Agent 会话：conv-1")
        );
    }

    @Test
    void deleteConversationDoesNotFailWhenCheckpointCleanupFails() {
        AgentConversationService service = service();
        when(conversationMapper.findByConversationId("conv-1")).thenReturn(ownedConversation("conv-1", "operator"));
        when(agentClient.deleteCheckpoint("conv-1")).thenReturn(false);

        service.deleteConversation("conv-1", "operator");

        verify(conversationMapper).markDeleted("conv-1", "operator");
        verify(agentClient).deleteCheckpoint("conv-1");
        verify(auditLogService).record(
                eq("删除会话"),
                eq("会话"),
                eq("conv-1"),
                eq("删除 Agent 会话：conv-1")
        );
    }

    private void whenInsertSetsId(Long id) {
        org.mockito.Mockito.doAnswer(invocation -> {
            AgentConversation conversation = invocation.getArgument(0);
            conversation.setId(id);
            return null;
        }).when(conversationMapper).insert(any(AgentConversation.class));
    }

    private AgentConversationService service() {
        return new AgentConversationService(
                conversationMapper,
                auditLogService,
                agentClient,
                agentRunMapper,
                objectMapper
        );
    }

    private AgentConversation ownedConversation(String conversationId, String ownerUsername) {
        return AgentConversation.builder()
                .id(1L)
                .conversationId(conversationId)
                .ownerUsername(ownerUsername)
                .status("ACTIVE")
                .build();
    }
}
