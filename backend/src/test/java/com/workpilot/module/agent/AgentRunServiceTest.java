package com.workpilot.module.agent;

import com.workpilot.pojo.vo.AuditActor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentToolGrantService;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.dto.AgentRunResumeRequest;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.service.impl.AgentAttachmentPersistenceService;
import com.workpilot.service.impl.AgentClient;
import com.workpilot.service.impl.AgentClient.AgentStreamCompletedEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamDeltaEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamEventHandler;
import com.workpilot.service.impl.AgentClient.AgentStreamHumanInterruptEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamStepEvent;
import com.workpilot.service.impl.AgentConversationService;
import com.workpilot.service.impl.AgentConversationService.AgentRunLock;
import com.workpilot.service.impl.AgentRunEventHub;
import com.workpilot.service.impl.AgentRunService;
import com.workpilot.service.impl.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.core.task.SyncTaskExecutor;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/** AgentRunService 单元测试：验证异步 run 创建和状态查询的业务行为。 */
@ExtendWith(MockitoExtension.class)
class AgentRunServiceTest {
    @Mock
    private AgentRunMapper agentRunMapper;
    @Mock
    private AgentToolGrantService grants;
    private final AuthSession actor = new AuthSession("session-1", 7L, "operator", "operator", null, java.util.List.of("OPERATOR"));

    @Mock
    private AgentConversationService conversationService;

    @Mock
    private AgentClient agentClient;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private AgentAttachmentPersistenceService attachmentPersistenceService;

    @Test
    void submitRunPersistsPendingRunAndCompletesInBackground() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentChatRequest request = new AgentChatRequest("conv-001", "Payment failures increased");
        when(conversationService.requireOwnedActiveConversation("conv-001", "operator"))
                .thenReturn(ownedConversation("conv-001", "operator"));
        AgentRunLock lock = new AgentRunLock("conv-001", "operator", "token-1");
        when(conversationService.acquireRunLock("conv-001", "operator")).thenReturn(lock);
        doAnswer(invocation -> {
            AgentRun run = invocation.getArgument(0);
            run.setId(12L);
            return null;
        }).when(agentRunMapper).insertPending(any(AgentRun.class));
        when(grants.issue(12L, null)).thenReturn("scope");
        when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .userMessage("Payment failures increased")
                .status("RUNNING")
                .build());
        doAnswer(invocation -> {
            AgentStreamEventHandler handler = invocation.getArgument(3);
            handler.onStep(new AgentStreamStepEvent("conv-001", "decide_retrieval", "step-1"));
            handler.onAnswerDelta(new AgentStreamDeltaEvent("conv-001", "Create a "));
            handler.onAnswerDelta(new AgentStreamDeltaEvent("conv-001", "high priority ticket."));
            handler.onCompleted(new AgentStreamCompletedEvent(
                    "conv-001",
                    "Create a high priority ticket.",
                    java.util.List.of("step-1", "step-2"),
                    java.util.List.of("knowledge://document/1/chunk/2"),
                    true
            ));
            return null;
        }).when(agentClient).streamChat(eq(request), eq("operator"), eq("scope"), any(AgentStreamEventHandler.class));

        AgentRunSubmitResponse response = service.submitRun(request, actor);

        ArgumentCaptor<AgentRun> captor = ArgumentCaptor.forClass(AgentRun.class);
        verify(agentRunMapper).insertPending(captor.capture());
        AgentRun persisted = captor.getValue();
        assertThat(persisted.getConversationId()).isEqualTo("conv-001");
        assertThat(persisted.getOwnerUserId()).isEqualTo(7L);
        assertThat(persisted.getOwnerUsername()).isEqualTo("operator");
        assertThat(persisted.getUserMessage()).isEqualTo("Payment failures increased");
        assertThat(persisted.getStatus()).isEqualTo("PENDING");
        assertThat(persisted.getSseToken()).isNotBlank();
        assertThat(persisted.getSseTokenExpiresAt()).isAfter(LocalDateTime.now());
        assertThat(response.runId()).isEqualTo(12L);
        assertThat(response.conversationId()).isEqualTo("conv-001");
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.sseToken()).isEqualTo(persisted.getSseToken());
        verify(agentRunMapper).markRunning(12L, "operator");
        verify(agentClient).streamChat(eq(request), eq("operator"), eq("scope"), any(AgentStreamEventHandler.class));
        verify(conversationService).touchConversation("conv-001", "operator");
        verify(agentRunMapper).markCompleted(
                eq(12L),
                eq("operator"),
                eq("Create a high priority ticket."),
                eq("[\"step-1\",\"step-2\"]"),
                eq("[\"knowledge://document/1/chunk/2\"]"),
                eq(true)
        );
        verify(conversationService).releaseRunLock(lock);
        verify(auditLogService).recordRun(new AuditActor(7L, "operator", 12L), "提交 Agent 任务", "PENDING");
        verify(auditLogService).recordRun(new AuditActor(7L, "operator", 12L), "完成 Agent 任务", "COMPLETED");
    }

    @Test
    void getRunStatusReturnsOwnedRunWithParsedJsonFields() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentRun run = AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .status("COMPLETED")
                .finalAnswer("Done")
                .stepsJson("[\"step-1\",\"step-2\"]")
                .citationsJson("[\"knowledge://document/1/chunk/2\"]")
                .ticketSuggested(true)
                .createdAt(LocalDateTime.now().minusSeconds(5))
                .startedAt(LocalDateTime.now().minusSeconds(4))
                .finishedAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
        when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(run);

        AgentRunStatusResponse response = service.getRunStatus(12L, " operator ");

        assertThat(response.runId()).isEqualTo(12L);
        assertThat(response.conversationId()).isEqualTo("conv-001");
        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.answer()).isEqualTo("Done");
        assertThat(response.steps()).containsExactly("step-1", "step-2");
        assertThat(response.citations()).containsExactly("knowledge://document/1/chunk/2");
        assertThat(response.ticketSuggested()).isTrue();
    }

    @Test
    void getRunStatusRejectsMissingOrOtherOwnerRun() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        when(agentRunMapper.findOwnedById(404L, "operator")).thenReturn(null);

        assertThatThrownBy(() -> service.getRunStatus(404L, "operator"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Agent 运行任务不存在");
    }

    @Test
    void submitRunMarksFailedAndReleasesLockWhenBackgroundExecutionFails() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentChatRequest request = new AgentChatRequest("conv-001", "Payment failures increased");
        when(conversationService.requireOwnedActiveConversation("conv-001", "operator"))
                .thenReturn(ownedConversation("conv-001", "operator"));
        AgentRunLock lock = new AgentRunLock("conv-001", "operator", "token-1");
        when(conversationService.acquireRunLock("conv-001", "operator")).thenReturn(lock);
        doAnswer(invocation -> {
            AgentRun run = invocation.getArgument(0);
            run.setId(12L);
            return null;
        }).when(agentRunMapper).insertPending(any(AgentRun.class));
        when(grants.issue(12L, null)).thenReturn("scope");
        when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .userMessage("Payment failures increased")
                .status("RUNNING")
                .build());
        doThrow(new IllegalStateException("ai-service unavailable"))
                .when(agentClient)
                .streamChat(eq(request), eq("operator"), eq("scope"), any(AgentStreamEventHandler.class));

        service.submitRun(request, actor);

        verify(grants).revoke("scope");
        verify(agentRunMapper).markFailed(12L, "operator", "ai-service unavailable");
        verify(auditLogService).recordRun(new AuditActor(7L, "operator", 12L), "Agent 任务失败", "FAILED");
        verify(conversationService).releaseRunLock(lock);
    }

    @Test
    void submitRunMarksWaitingForHumanWhenStreamInterrupts() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentChatRequest request = new AgentChatRequest("conv-001", "Create a ticket");
        when(conversationService.requireOwnedActiveConversation("conv-001", "operator"))
                .thenReturn(ownedConversation("conv-001", "operator"));
        AgentRunLock lock = new AgentRunLock("conv-001", "operator", "token-1");
        when(conversationService.acquireRunLock("conv-001", "operator")).thenReturn(lock);
        doAnswer(invocation -> {
            AgentRun run = invocation.getArgument(0);
            run.setId(12L);
            return null;
        }).when(agentRunMapper).insertPending(any(AgentRun.class));
        when(grants.issue(12L, null)).thenReturn("scope");
        when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .userMessage("Create a ticket")
                .status("RUNNING")
                .build());
        doAnswer(invocation -> {
            AgentStreamEventHandler handler = invocation.getArgument(3);
            handler.onStep(new AgentStreamStepEvent("conv-001", "human_approval", "等待人工确认"));
            handler.onHumanInterrupt(new AgentStreamHumanInterruptEvent(
                    "conv-001",
                    "interrupt-1",
                    "create_ticket",
                    "call-1",
                    "是否创建工单？",
                    java.util.Map.of("title", "支付失败"),
                    java.util.List.of("approve", "reject", "edit")
            ));
            return null;
        }).when(agentClient).streamChat(eq(request), eq("operator"), eq("scope"), any(AgentStreamEventHandler.class));

        service.submitRun(request, actor);

        verify(grants).remember(eq(new AuditActor(7L, "operator", 12L)), any(AgentStreamHumanInterruptEvent.class), any(String.class));
        verify(grants).revoke("scope");
        verify(agentRunMapper).markWaitingForHuman(12L, "operator", "[\"等待人工确认\"]");
        verify(agentRunMapper, never()).markFailed(eq(12L), eq("operator"), any());
        verify(agentRunMapper, never()).markCompleted(eq(12L), eq("operator"), any(), any(), any(), eq(false));
        verify(conversationService).releaseRunLock(lock);
    }

    @Test
    void submitRunRejectsWhenConversationHasWaitingHumanRunAndReleasesLock() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentChatRequest request = new AgentChatRequest("conv-001", "New question");
        when(conversationService.requireOwnedActiveConversation("conv-001", "operator"))
                .thenReturn(ownedConversation("conv-001", "operator"));
        AgentRunLock lock = new AgentRunLock("conv-001", "operator", "token-1");
        when(conversationService.acquireRunLock("conv-001", "operator")).thenReturn(lock);
        when(agentRunMapper.countWaitingForHuman("conv-001", "operator")).thenReturn(1);

        assertThatThrownBy(() -> service.submitRun(request, actor))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("当前会话有待确认操作");

        verify(conversationService).releaseRunLock(lock);
        verify(agentRunMapper, never()).insertPending(any(AgentRun.class));
        verify(agentClient, never()).streamChat(any(), any(), any(), any());
    }

    @Test
    void resumeRunContinuesWaitingRunAndCompletesIt() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentRun waitingRun = AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .userMessage("Create a ticket")
                .status("WAITING_FOR_HUMAN")
                .stepsJson("[\"等待人工确认\"]")
                .build();
        AgentRun runningRun = AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .userMessage("Create a ticket")
                .status("RUNNING")
                .stepsJson("[\"等待人工确认\"]")
                .build();
        when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(waitingRun, runningRun);
        when(agentRunMapper.resumeWaiting(eq(waitingRun), any(), any(), any())).thenAnswer(invocation -> {
            // 模拟原子接管保存的订阅和审批摘要，后续重发读取同一份结果。
            runningRun.setSseToken(invocation.getArgument(1));
            runningRun.setSseTokenExpiresAt(invocation.getArgument(2));
            runningRun.setResumeHash(invocation.getArgument(3));
            return 1;
        });
        var approved = new AgentToolGrantService.Action("create_ticket", java.util.Map.of("title", "工单"), null, "card-1");
        when(grants.review(AuditActor.agent(waitingRun), java.util.Map.of("type", "approve"))).thenReturn(approved);
        when(grants.issue(12L, approved)).thenReturn("resumed");
        AgentRunLock lock = new AgentRunLock("conv-001", "operator", "token-1");
        when(conversationService.acquireRunLock("conv-001", "operator")).thenReturn(lock);
        doAnswer(invocation -> {
            AgentStreamEventHandler handler = invocation.getArgument(3);
            handler.onStep(new AgentStreamStepEvent("conv-001", "execute_approved_action", "执行已确认操作"));
            handler.onAnswerDelta(new AgentStreamDeltaEvent("conv-001", "工单已创建。"));
            handler.onCompleted(new AgentStreamCompletedEvent(
                    "conv-001",
                    "",
                    java.util.List.of(),
                    java.util.List.of(),
                    false
            ));
            return null;
        }).when(agentClient).streamResume(eq("conv-001"), eq(java.util.Map.of("type", "approve")), eq("resumed"), any(AgentStreamEventHandler.class));

        AgentRunSubmitResponse response = service.resumeRun(
                12L,
                new AgentRunResumeRequest("approve", null, null, "card-1"),
                actor
        );

        assertThat(response.runId()).isEqualTo(12L);
        assertThat(response.status()).isEqualTo("RUNNING");
        assertThat(response.sseToken()).isNotBlank();
        verify(grants).revoke("resumed");
        var retry = new AgentRunResumeRequest("approve", null, null, "card-1");
        assertThat(service.resumeRun(12L, retry, actor)).isEqualTo(response);
        // 任务已结束也能订阅已有结果；过期则只能查看运行记录，不能再次调度。
        runningRun.setStatus("COMPLETED");
        var completed = service.resumeRun(12L, retry, actor);
        assertThat(completed.status()).isEqualTo("COMPLETED");
        assertThat(completed.sseToken()).isEqualTo(response.sseToken());
        assertThatThrownBy(() -> service.resumeRun(12L,
                new AgentRunResumeRequest("reject", null, null, "card-1"), actor)).hasMessageContaining("409");
        assertThatThrownBy(() -> service.resumeRun(12L,
                new AgentRunResumeRequest("approve", null, null, "card-2"), actor)).hasMessageContaining("409");
        runningRun.setSseTokenExpiresAt(LocalDateTime.now().minusMinutes(1));
        assertThatThrownBy(() -> service.resumeRun(12L, retry, actor)).hasMessageContaining("订阅已过期");
        verify(agentRunMapper).resumeWaiting(eq(waitingRun), eq(response.sseToken()), any(LocalDateTime.class), any());
        verify(agentClient).streamResume(eq("conv-001"), eq(java.util.Map.of("type", "approve")), eq("resumed"), any(AgentStreamEventHandler.class));
        verify(agentRunMapper).markCompleted(
                eq(12L),
                eq("operator"),
                eq("工单已创建。"),
                eq("[\"等待人工确认\",\"执行已确认操作\"]"),
                eq("[]"),
                eq(false)
        );
        verify(conversationService).touchConversation("conv-001", "operator");
        verify(conversationService).releaseRunLock(lock);
    }

    @Test
    void openRunEventsAcceptsValidSseTokenAndCompletesFinishedRun() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentRun run = AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .status("COMPLETED")
                .finalAnswer("Done")
                .stepsJson("[\"step-1\"]")
                .citationsJson("[]")
                .ticketSuggested(false)
                .sseToken("token-1")
                .sseTokenExpiresAt(LocalDateTime.now().plusMinutes(1))
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
        when(agentRunMapper.findBySseToken(12L, "token-1")).thenReturn(run);

        assertThat(service.openRunEvents(12L, "token-1")).isNotNull();

        verify(agentRunMapper, times(1)).findBySseToken(12L, "token-1");
    }

    @Test
    void openRunEventsRejectsExpiredSseToken() {
        AgentRunService service = new AgentRunService(
                agentRunMapper,
                conversationService,
                agentClient,
                grants,
                auditLogService,
                new ObjectMapper(),
                new AgentRunEventHub(),
                attachmentPersistenceService,
                new SyncTaskExecutor(),
                new SyncTaskExecutor()
        );
        AgentRun run = AgentRun.builder()
                .id(12L)
                .conversationId("conv-001")
                .ownerUsername("operator")
                .ownerUserId(7L)
                .status("RUNNING")
                .sseToken("token-1")
                .sseTokenExpiresAt(LocalDateTime.now().minusSeconds(1))
                .build();
        when(agentRunMapper.findBySseToken(12L, "token-1")).thenReturn(run);

        assertThatThrownBy(() -> service.openRunEvents(12L, "token-1"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("SSE 订阅 token 已过期");
    }

    /** 同名用户或无法核实归属的历史运行不能使用人工确认恢复。 */
    @Test
    void resumeRequiresStableOwnerId() {
        AgentRunService service = new AgentRunService(agentRunMapper, conversationService, agentClient, grants,
                auditLogService, new ObjectMapper(), new AgentRunEventHub(), attachmentPersistenceService,
                new SyncTaskExecutor(), new SyncTaskExecutor());
        for (Long ownerId : new Long[]{null, 99L}) {
            AgentRun run = AgentRun.builder().ownerUserId(ownerId).ownerUsername("operator").status("WAITING_FOR_HUMAN").build();
            when(agentRunMapper.findOwnedById(12L, "operator")).thenReturn(run);
            assertThatThrownBy(() -> service.resumeRun(12L, new AgentRunResumeRequest("approve", null, null, null), actor))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        }
        org.mockito.Mockito.verifyNoInteractions(grants, agentClient, conversationService);
    }

    private AgentConversation ownedConversation(String conversationId, String ownerUsername) {
        return AgentConversation.builder()
                .conversationId(conversationId)
                .ownerUsername(ownerUsername)
                .status("ACTIVE")
                .build();
    }
}
