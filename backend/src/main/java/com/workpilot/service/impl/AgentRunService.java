package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.common.RequestFingerprint;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.pojo.dto.AgentRunResumeRequest;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunAttachmentResponse;
import com.workpilot.pojo.vo.AgentRunDerivedAttachmentResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.service.impl.AgentConversationService.AgentRunLock;
import com.workpilot.service.impl.AgentClient.AgentStreamCompletedEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamDeltaEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamEventHandler;
import com.workpilot.service.impl.AgentClient.AgentStreamFailedEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamHumanInterruptEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamStepEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * Agent 异步运行任务服务：负责创建 run 记录和查询当前用户的 run 状态。
 */
@Service
@Slf4j
public class AgentRunService {
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_RUNNING = "RUNNING";
    private static final String STATUS_WAITING_FOR_HUMAN = "WAITING_FOR_HUMAN";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_FAILED = "FAILED";
    private static final int SSE_TOKEN_TTL_MINUTES = 10;
    private static final long SSE_TIMEOUT_MILLIS = 10 * 60 * 1000L;  // 10 分钟
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<AgentRunAttachmentResponse>> ATTACHMENT_LIST_TYPE = new TypeReference<>() {
    };

    private final AgentRunMapper agentRunMapper;
    private final AgentConversationService conversationService;
    private final AgentClient agentClient;
    private final AgentToolGrantService grants;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final AgentRunEventHub agentRunEventHub;
    private final AgentAttachmentPersistenceService attachmentPersistenceService;
    private final TaskExecutor agentRunTaskExecutor;
    private final TaskExecutor agentRunSseTaskExecutor;

    public AgentRunService(
            AgentRunMapper agentRunMapper,
            AgentConversationService conversationService,
            AgentClient agentClient,
            AgentToolGrantService grants,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            AgentRunEventHub agentRunEventHub,
            AgentAttachmentPersistenceService attachmentPersistenceService,
            @Qualifier("agentRunTaskExecutor") TaskExecutor agentRunTaskExecutor,
            @Qualifier("agentRunSseTaskExecutor") TaskExecutor agentRunSseTaskExecutor
    ) {
        this.agentRunMapper = agentRunMapper;
        this.conversationService = conversationService;
        this.agentClient = agentClient;
        this.grants = grants;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.agentRunEventHub = agentRunEventHub;
        this.attachmentPersistenceService = attachmentPersistenceService;
        this.agentRunTaskExecutor = agentRunTaskExecutor;
        this.agentRunSseTaskExecutor = agentRunSseTaskExecutor;
    }

    /**
     * 创建 PENDING 状态的 Agent 异步运行任务，并返回后续 SSE 订阅所需的 token。
     */
    public AgentRunSubmitResponse submitRun(AgentChatRequest request, AuthSession session) {
        // 检查会话状态，确保会话存在且属于当前用户
        AgentConversation conversation = conversationService.requireOwnedActiveConversation(
                request.conversationId(),
                session.username()
        );
        // 获取会话运行锁，确保同一会话没有并发的运行任务
        AgentRunLock runLock = conversationService.acquireRunLock(conversation.getConversationId(), conversation.getOwnerUsername());

        AgentRun run = AgentRun.builder()
                .conversationId(conversation.getConversationId())
                .ownerUsername(conversation.getOwnerUsername())
                .ownerUserId(session.userId())
                .userMessage(request.message())
                .attachmentsJson(toAttachmentsJson(request.attachments()))
                .status(STATUS_PENDING)
                .sseToken(createSseToken())
                .sseTokenExpiresAt(LocalDateTime.now().plusMinutes(SSE_TOKEN_TTL_MINUTES))
                .build();
        try {
            ensureConversationHasNoWaitingHumanRun(conversation.getConversationId(), conversation.getOwnerUsername());
            agentRunMapper.insertPending(run);
            persistRunAttachments(run, request.attachments());
            conversationService.fillConversationTitleIfBlank(
                    run.getConversationId(),
                    run.getOwnerUsername(),
                    run.getUserMessage()
            );
        } catch (RuntimeException error) {
            conversationService.releaseRunLock(runLock);
            throw error;
        }

        AuditActor actor = AuditActor.agent(run);
        try {
            auditLogService.recordRun(actor, "提交 Agent 任务", "PENDING");
            agentRunTaskExecutor.execute(() -> executeRun(actor, runLock, request.attachments()));
        } catch (RuntimeException error) {
            try {
                markRunFailed(actor, error);
            } finally {
                conversationService.releaseRunLock(runLock);
            }
            throw error;
        }
        return new AgentRunSubmitResponse(
                run.getId(),
                run.getConversationId(),
                run.getStatus(),
                run.getSseToken()
        );
    }

    /** 持久化本次 run 的附件详情；失败时不阻断已提交的 Agent 运行任务。 */
    private void persistRunAttachments(AgentRun run, List<AgentChatAttachment> attachments) {
        try {
            attachmentPersistenceService.persistRunAttachments(
                    run.getId(),
                    run.getConversationId(),
                    run.getOwnerUsername(),
                    attachments
            );
        } catch (RuntimeException error) {
            log.warn(
                    "Agent 附件详情持久化失败，不阻断运行任务，runId={}，异常类型={}，message={}",
                    run.getId(),
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
        }
    }

    /**
     * 查询当前用户拥有的 Agent 异步运行任务状态。
     */
    public AgentRunStatusResponse getRunStatus(Long runId, String currentUsername) {
        AgentRun run = agentRunMapper.findOwnedById(runId, requireUsername(currentUsername));
        if (run == null) {
            throw new ResponseStatusException(NOT_FOUND, "Agent 运行任务不存在");
        }
        return toStatusResponse(run);
    }

    /** 校验附件归属于当前用户的指定 run，并返回下载所需的附件元数据。 */
    public AgentRunAttachmentContent resolveAttachmentContent(Long runId, String currentUsername, String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "附件 objectKey 不能为空");
        }
        AgentRun run = agentRunMapper.findOwnedById(runId, requireUsername(currentUsername));
        if (run == null) {
            throw new ResponseStatusException(NOT_FOUND, "Agent 运行任务不存在");
        }
        return findAttachmentContent(parseAttachmentList(run.getAttachmentsJson(), run.getId()), objectKey)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "附件不存在或不属于当前运行任务"));
    }

    /**
     * 恢复等待人工确认的 Agent run，并返回新的 SSE token 供前端订阅后续事件。
     */
    public AgentRunSubmitResponse resumeRun(Long runId, AgentRunResumeRequest request, AuthSession session) {
        String ownerUsername = requireUsername(session.username());
        AgentRun run = agentRunMapper.findOwnedById(runId, ownerUsername);
        // 账号同名也不代表同一人，缺失稳定归属的历史运行不能恢复执行。
        if (run == null || run.getOwnerUserId() == null || !run.getOwnerUserId().equals(session.userId())) {
            throw new ResponseStatusException(NOT_FOUND, "Agent 运行任务不存在");
        }
        if (!List.of("approve", "edit", "reject").contains(request.type().trim().toLowerCase(java.util.Locale.ROOT))) {
            throw new ResponseStatusException(BAD_REQUEST, "不支持的人工确认类型");
        }
        Map<String, Object> resumePayload = buildResumePayload(request);
        String resumeHash = RequestFingerprint.of(request.approvalId(), resumePayload);
        if (!STATUS_WAITING_FOR_HUMAN.equals(run.getStatus())) {
            // 响应丢失后重试：复用原订阅，不重复消费草稿、清空事件或重新调度任务。
            if (!resumeHash.equals(run.getResumeHash())) {
                throw new ResponseStatusException(CONFLICT, "该审批已处理或决定不一致，请刷新运行状态");
            }
            if (run.getSseTokenExpiresAt() == null || !run.getSseTokenExpiresAt().isAfter(LocalDateTime.now())) {
                throw new ResponseStatusException(CONFLICT, "审批已处理，订阅已过期，请查看运行记录");
            }
            return new AgentRunSubmitResponse(runId, run.getConversationId(), run.getStatus(), run.getSseToken());
        }
        AgentRunLock runLock = conversationService.acquireRunLock(run.getConversationId(), run.getOwnerUsername());
        String sseToken = createSseToken();
        LocalDateTime sseTokenExpiresAt = LocalDateTime.now().plusMinutes(SSE_TOKEN_TTL_MINUTES);
        AuditActor actor = AuditActor.agent(run);
        boolean claimed = false;
        try {
            grants.requireCurrentApproval(runId, request.approvalId());
            // 只有接管本次等待的请求才能清空事件、消费草稿并记录决定。
            claimed = agentRunMapper.resumeWaiting(run, sseToken, sseTokenExpiresAt, resumeHash) == 1;
            if (!claimed) {
                throw new ResponseStatusException(CONFLICT, "本次确认已处理，请刷新运行状态");
            }
            agentRunEventHub.reset(runId);
            var approved = grants.review(actor, resumePayload);
            agentRunTaskExecutor.execute(() -> executeResume(actor, runLock, resumePayload, approved));
        } catch (RuntimeException error) {
            try {
                if (claimed) {
                    markRunFailed(actor, error);
                }
            } finally {
                conversationService.releaseRunLock(runLock);
            }
            throw error;
        }

        return new AgentRunSubmitResponse(
                runId,
                run.getConversationId(),
                STATUS_RUNNING,
                sseToken
        );
    }

    /**
     * 创建 Agent run 的 SSE 订阅连接，并按状态变化向前端推送事件。
     */
    public SseEmitter openRunEvents(Long runId, String token) {
        AgentRun initialRun = requireRunBySseToken(runId, token);
        if (STATUS_COMPLETED.equals(initialRun.getStatus()) || STATUS_FAILED.equals(initialRun.getStatus())) {
            return completedRunEmitter(initialRun);
        }
        return agentRunEventHub.open(initialRun.getId(), SSE_TIMEOUT_MILLIS);
    }

    /**
     * 在后台执行 Agent run，负责推进状态、保存最终结果并释放会话运行锁。
     */
    private void executeRun(AuditActor actor, AgentRunLock runLock, List<AgentChatAttachment> attachments) {
        Long runId = actor.runId();
        String ownerUsername = actor.username();
        try {
            agentRunMapper.markRunning(runId, ownerUsername);
            AgentRun run = agentRunMapper.findOwnedById(runId, ownerUsername);
            if (run == null) {
                throw new IllegalStateException("Agent 运行任务不存在");
            }
            AgentRunStatusResponse runningStatus = toStatusResponse(run);
            agentRunEventHub.publish(runId, "run_status", runStatusPayload(runningStatus));
            agentRunEventHub.publish(runId, "run_started", runStatusPayload(runningStatus));

            //把 ai-service 陆续返回的内容暂存在内存里，等流结束后，供后端判断执行结果、组织完整回答并落库.SSE实时推送与其无关
            StreamRunAccumulator accumulator = new StreamRunAccumulator();
            AgentChatRequest request = new AgentChatRequest(
                    run.getConversationId(),
                    run.getUserMessage(),
                    attachments
            );
            AgentStreamEventHandler handler = new AgentStreamEventHandler() {
                /** 接收 ai-service step 事件，缓存步骤并实时推送给前端。 */
                @Override
                public void onStep(AgentStreamStepEvent event) {
                    if (event.message() == null || event.message().isBlank()) {
                        return;
                    }
                    int stepIndex = accumulator.steps().size();
                    accumulator.steps().add(event.message());
                    agentRunEventHub.publish(runId, "step", stepPayload(runId, stepIndex, event.message()));
                }

                /** 接收 ai-service answer_delta 事件，拼接回答并实时推送给前端。 */
                @Override
                public void onAnswerDelta(AgentStreamDeltaEvent event) {
                    if (event.delta() == null || event.delta().isEmpty()) {
                        return;
                    }
                    accumulator.answer().append(event.delta());
                    agentRunEventHub.publish(runId, "answer_delta", answerDeltaPayload(runId, run.getConversationId(), event.delta()));
                }

                /** 接收 ai-service completed 事件，暂存最终响应，等待流结束后统一落库。 */
                @Override
                public void onCompleted(AgentStreamCompletedEvent event) {
                    accumulator.completedEvent(event);
                }

                /** 接收 ai-service failed 事件，并转为运行异常交给统一失败流程处理。 */
                @Override
                public void onFailed(AgentStreamFailedEvent event) {
                    String message = event.message();
                    if (message == null || message.isBlank()) {
                        message = "AI 服务流式执行失败：" + event.error();
                    }
                    throw new AgentStreamFailedException(message);
                }

                /** 接收 ai-service human_interrupt 事件，并实时推送给前端进行人工确认。 */
                @Override
                public void onHumanInterrupt(AgentStreamHumanInterruptEvent event) {
                    accumulator.humanInterruptEvent(event);
                }
            };
            String grant = grants.issue(runId, null);
            try {
                agentClient.streamChat(request, ownerUsername, grant, handler);
            } finally {
                grants.revoke(grant);
            }
            if (accumulator.completedEvent() == null) {
                if (accumulator.humanInterruptEvent() != null) {
                    waitForApproval(run, accumulator);
                    return;  //结束后台运行，等待人工确认，确认后调用 resume接口 继续执行
                }
                throw new IllegalStateException("AI 服务流式响应未返回 completed 事件");
            }

            //agent streaming 执行完成，更新数据库记录状态和结果
            AgentStreamCompletedEvent completedEvent = accumulator.completedEvent();

            String finalAnswer = completedEvent.answer() == null || completedEvent.answer().isBlank()
                    ? accumulator.answer().toString()
                    : completedEvent.answer();
            List<String> finalSteps = completedEvent.steps().isEmpty()
                    ? accumulator.steps()
                    : completedEvent.steps();

            conversationService.touchConversation(runLock.conversationId(), runLock.ownerUsername());
            agentRunMapper.markCompleted(
                    runId,
                    ownerUsername,
                    finalAnswer,
                    toJson(finalSteps),
                    toJson(completedEvent.citations()),
                    completedEvent.ticketSuggested()
            );
            agentRunEventHub.complete(runId, "completed", completedStatus(
                    run,
                    finalAnswer,
                    finalSteps,
                    completedEvent.citations(),
                    completedEvent.ticketSuggested()
            ));
            auditLogService.recordRun(actor, "完成 Agent 任务", "COMPLETED");
        } catch (RuntimeException error) {
            String errorMessage = markRunFailed(actor, error);
            agentRunEventHub.complete(runId, "failed", failedStatus(runId, runLock.conversationId(), errorMessage));
        } finally {
            conversationService.releaseRunLock(runLock);
        }
    }

    /**
     * 在后台恢复等待人工确认的 Agent run，负责处理 resume 后的流式事件和最终落库。
     */
    private void executeResume(AuditActor actor, AgentRunLock runLock, Map<String, Object> resumePayload,
                               AgentToolGrantService.Action approved) {
        Long runId = actor.runId();
        String ownerUsername = actor.username();
        try {
            AgentRun run = agentRunMapper.findOwnedById(runId, ownerUsername);
            if (run == null) {
                throw new IllegalStateException("Agent 运行任务不存在");
            }
            AgentRunStatusResponse runningStatus = toStatusResponse(run);
            agentRunEventHub.publish(runId, "run_status", runStatusPayload(runningStatus));

            StreamRunAccumulator accumulator = new StreamRunAccumulator(parseStringList(run.getStepsJson(), run.getId(), "steps_json"));
            AgentStreamEventHandler handler = new AgentStreamEventHandler() {
                /** 接收 ai-service step 事件，缓存步骤并实时推送给前端。 */
                @Override
                public void onStep(AgentStreamStepEvent event) {
                    if (event.message() == null || event.message().isBlank()) {
                        return;
                    }
                    int stepIndex = accumulator.steps().size();
                    accumulator.steps().add(event.message());
                    agentRunEventHub.publish(runId, "step", stepPayload(runId, stepIndex, event.message()));
                }

                /** 接收 ai-service answer_delta 事件，拼接回答并实时推送给前端。 */
                @Override
                public void onAnswerDelta(AgentStreamDeltaEvent event) {
                    if (event.delta() == null || event.delta().isEmpty()) {
                        return;
                    }
                    accumulator.answer().append(event.delta());
                    agentRunEventHub.publish(runId, "answer_delta", answerDeltaPayload(runId, run.getConversationId(), event.delta()));
                }

                /** 接收 ai-service completed 事件，暂存最终响应，等待流结束后统一落库。 */
                @Override
                public void onCompleted(AgentStreamCompletedEvent event) {
                    accumulator.completedEvent(event);
                }

                /** 接收 ai-service failed 事件，并转为运行异常交给统一失败流程处理。 */
                @Override
                public void onFailed(AgentStreamFailedEvent event) {
                    String message = event.message();
                    if (message == null || message.isBlank()) {
                        message = "AI 服务流式执行失败：" + event.error();
                    }
                    throw new AgentStreamFailedException(message);
                }

                /** 接收 ai-service human_interrupt 事件，并实时推送给前端进行人工确认。 */
                @Override
                public void onHumanInterrupt(AgentStreamHumanInterruptEvent event) {
                    accumulator.humanInterruptEvent(event);
                }
            };
            String grant = grants.issue(runId, approved);
            try {
                agentClient.streamResume(run.getConversationId(), resumePayload, grant, handler);
            } finally {
                grants.revoke(grant);
            }
            if (accumulator.completedEvent() == null) {
                if (accumulator.humanInterruptEvent() != null) {
                    waitForApproval(run, accumulator);
                    return;
                }
                throw new IllegalStateException("AI 服务 resume 流式响应未返回 completed 事件");
            }

            AgentStreamCompletedEvent completedEvent = accumulator.completedEvent();
            String finalAnswer = completedEvent.answer() == null || completedEvent.answer().isBlank()
                    ? accumulator.answer().toString()
                    : completedEvent.answer();
            List<String> finalSteps = completedEvent.steps().isEmpty()
                    ? accumulator.steps()
                    : completedEvent.steps();

            conversationService.touchConversation(runLock.conversationId(), runLock.ownerUsername());
            agentRunMapper.markCompleted(
                    runId,
                    ownerUsername,
                    finalAnswer,
                    toJson(finalSteps),
                    toJson(completedEvent.citations()),
                    completedEvent.ticketSuggested()
            );
            agentRunEventHub.complete(runId, "completed", completedStatus(
                    run,
                    finalAnswer,
                    finalSteps,
                    completedEvent.citations(),
                    completedEvent.ticketSuggested()
            ));
            auditLogService.recordRun(actor, "恢复并完成 Agent 任务", "COMPLETED");
        } catch (RuntimeException error) {
            String errorMessage = markRunFailed(actor, error);
            agentRunEventHub.complete(runId, "failed", failedStatus(runId, runLock.conversationId(), errorMessage));
        } finally {
            conversationService.releaseRunLock(runLock);
        }
    }

    /**
     * 在旧委托失效、待确认动作和运行状态保存后，再通知前端可以审批。
     * @param run 当前运行
     * @param accumulator 已收到的步骤和中断事件
     * @return 无，等待新的恢复请求
     */
    private void waitForApproval(AgentRun run, StreamRunAccumulator accumulator) {
        Long runId = run.getId();
        AgentStreamHumanInterruptEvent event = accumulator.humanInterruptEvent();
        // 每次中断单独编号；即使同一 run 再次审批，也不能重复使用上一张卡片的操作号。
        String approvalId = UUID.randomUUID().toString();
        var snapshot = grants.remember(AuditActor.agent(run), event, approvalId);
        agentRunMapper.markWaitingForHuman(runId, run.getOwnerUsername(), toJson(accumulator.steps()));
        agentRunEventHub.publish(runId, "run_status",
                runStatusPayload(runId, run.getConversationId(), STATUS_WAITING_FOR_HUMAN));
        agentRunEventHub.publish(runId, "human_interrupt", humanInterruptPayload(runId, event, approvalId, snapshot));
    }

    /**
     * 将 Agent run 标记为失败，并记录可读错误信息。
     */
    private String markRunFailed(AuditActor actor, RuntimeException error) {
        Long runId = actor.runId();
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            message = "Agent 运行失败：" + error.getClass().getSimpleName();
        }
        agentRunMapper.markFailed(runId, actor.username(), message);
        auditLogService.recordRun(actor, "Agent 任务失败", "FAILED");
        log.warn(
                "Agent 异步运行失败，runId={}，异常类型={}，message={}",
                runId,
                error.getClass().getSimpleName(),
                message
        );
        return message;
    }

    /**
     * 为已经结束的 run 创建一次性 SSE 响应，供页面刷新或断线后重新订阅时获取终态。
     */
    private SseEmitter completedRunEmitter(AgentRun run) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        agentRunSseTaskExecutor.execute(() -> {
            try {
                AgentRunStatusResponse status = toStatusResponse(run);
                sendEvent(emitter, 1L, "run_status", runStatusPayload(status));
                sendEvent(emitter, 2L, status.status().toLowerCase(), status);
                emitter.complete();
            } catch (IOException | RuntimeException error) {
                emitter.completeWithError(error);
            }
        });
        return emitter;
    }

    /**
     * 校验 SSE token 并返回对应 run；token 不存在或过期时拒绝订阅。
     */
    private AgentRun requireRunBySseToken(Long runId, String token) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(UNAUTHORIZED, "SSE 订阅 token 不能为空");
        }
        AgentRun run = loadRunBySseToken(runId, token.trim());
        if (run.getSseTokenExpiresAt() == null || run.getSseTokenExpiresAt().isBefore(LocalDateTime.now())) {
            throw new ResponseStatusException(UNAUTHORIZED, "SSE 订阅 token 已过期");
        }
        return run;
    }

    /**
     * 按 runId 和 SSE token 读取 run；连接建立后复用该查询获取最新状态。
     */
    private AgentRun loadRunBySseToken(Long runId, String token) {
        AgentRun run = agentRunMapper.findBySseToken(runId, token);
        if (run == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "SSE 订阅 token 无效");
        }
        return run;
    }

    /**
     * 向 SSE 连接写入一个具名事件。
     */
    private void sendEvent(SseEmitter emitter, long eventId, String eventName, Object payload) throws IOException {
        emitter.send(SseEmitter.event()
                .id(String.valueOf(eventId))
                .name(eventName)
                .data(payload));
    }

    /**
     * 构建 run 状态事件载荷，供 run_status、run_started 和 heartbeat 复用。
     */
    private Map<String, Object> runStatusPayload(AgentRunStatusResponse status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", status.runId());
        payload.put("conversationId", status.conversationId());
        payload.put("status", status.status());
        payload.put("updatedAt", status.updatedAt());
        return payload;
    }

    /**
     * 构建轻量 run 状态事件载荷，供人工确认中断这类尚未落库完成的状态实时推送。
     */
    private Map<String, Object> runStatusPayload(Long runId, String conversationId, String status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("conversationId", conversationId);
        payload.put("status", status);
        payload.put("updatedAt", LocalDateTime.now());
        return payload;
    }

    /**
     * 构建单条执行步骤事件载荷。
     */
    private Map<String, Object> stepPayload(Long runId, int stepIndex, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("index", stepIndex);
        payload.put("message", message);
        return payload;
    }

    /**
     * 构建回答文本增量事件载荷。
     */
    private Map<String, Object> answerDeltaPayload(Long runId, String conversationId, String delta) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("conversationId", conversationId);
        payload.put("delta", delta);
        return payload;
    }

    /**
     * 根据运行 runId、中断 event、卡片编号 approvalId 和可选工单快照 snapshot 构造确认事件，返回 SSE 载荷。
     */
    private Map<String, Object> humanInterruptPayload(Long runId, AgentStreamHumanInterruptEvent event,
                                                       String approvalId, AgentToolGrantService.TicketSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("approvalId", approvalId);
        payload.put("conversationId", event.conversationId());
        payload.put("interruptId", event.interruptId());
        payload.put("actionType", event.actionType());
        payload.put("toolCallId", event.toolCallId());
        payload.put("message", event.message());
        payload.put("payload", event.payload());
        payload.put("allowedDecisions", event.allowedDecisions());
        if (snapshot != null) {
            payload.put("ticketSnapshot", snapshot);
        } else if ("update_ticket_status".equals(event.actionType())) {
            // 预检之后可能被撤权，仍允许拒绝并恢复对话，但不展示目标内容或允许写入。
            payload.put("message", "工单不存在或已无修改权限，请拒绝本次操作");
            payload.put("allowedDecisions", List.of("reject"));
        }
        return payload;
    }

    /**
     * 将前端人工确认请求转换为 ai-service Command.resume 载荷。
     */
    private Map<String, Object> buildResumePayload(AgentRunResumeRequest request) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", request.type().trim().toLowerCase(java.util.Locale.ROOT));
        if (request.payload() != null && !request.payload().isEmpty()) {
            payload.put("payload", request.payload());
        }
        if (request.reason() != null && !request.reason().isBlank()) {
            payload.put("reason", request.reason().trim());
        }
        return payload;
    }

    /**
     * 拒绝在同一会话存在待人工确认 run 时提交新 run，避免覆盖未恢复的 LangGraph checkpoint。
     */
    private void ensureConversationHasNoWaitingHumanRun(String conversationId, String ownerUsername) {
        int waitingRuns = agentRunMapper.countWaitingForHuman(conversationId, ownerUsername);
        if (waitingRuns > 0) {
            throw new ResponseStatusException(CONFLICT, "当前会话有待确认操作，请先处理后再继续提问");
        }
    }


    /**
     * 构建 Agent 成功完成后的前端状态响应。
     */
    private AgentRunStatusResponse completedStatus(
            AgentRun run,
            String answer,
            List<String> steps,
            List<String> citations,
            boolean ticketSuggested
    ) {
        return new AgentRunStatusResponse(
                run.getId(),
                run.getConversationId(),
                STATUS_COMPLETED,
                answer,
                steps,
                citations,
                parseAttachmentList(run.getAttachmentsJson(), run.getId()),
                ticketSuggested,
                null,
                run.getCreatedAt(),
                run.getStartedAt(),
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }

    /**
     * 构建 Agent 失败后的前端状态响应。
     */
    private AgentRunStatusResponse failedStatus(Long runId, String conversationId, String errorMessage) {
        return new AgentRunStatusResponse(
                runId,
                conversationId,
                STATUS_FAILED,
                null,
                List.of(),
                List.of(),
                List.of(),
                false,
                errorMessage,
                null,
                null,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }


    /** 在原始附件和派生附件中查找指定 objectKey 对应的下载元数据。 */
    private java.util.Optional<AgentRunAttachmentContent> findAttachmentContent(List<AgentRunAttachmentResponse> attachments, String objectKey) {
        for (AgentRunAttachmentResponse attachment : attachments) {
            if (objectKey.equals(attachment.objectKey())) {
                return java.util.Optional.of(new AgentRunAttachmentContent(
                        attachment.fileName(),
                        attachment.contentType(),
                        attachment.objectKey()
                ));
            }
            for (AgentRunDerivedAttachmentResponse derived : attachment.derivedAttachments()) {
                if (objectKey.equals(derived.objectKey())) {
                    return java.util.Optional.of(new AgentRunAttachmentContent(
                            derived.fileName(),
                            derived.contentType(),
                            derived.objectKey()
                    ));
                }
            }
        }
        return java.util.Optional.empty();
    }

    /** 将聊天附件转换为仅包含元数据的响应对象，避免持久化附件正文。 */
    private List<AgentRunAttachmentResponse> toAttachmentResponses(List<AgentChatAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        return attachments.stream()
                .map(attachment -> new AgentRunAttachmentResponse(
                        attachment.fileName(),
                        attachment.contentType(),
                        attachment.modality(),
                        attachment.objectKey(),
                        attachment.fileSize(),
                        attachment.charCount(),
                        attachment.truncated(),
                        attachment.status(),
                        attachment.errorMessage(),
                        toDerivedAttachmentResponses(attachment.derivedAttachments())
                ))
                .toList();
    }

    /** 将派生附件转换为仅包含元数据的响应对象，避免持久化派生资源正文。 */
    private List<AgentRunDerivedAttachmentResponse> toDerivedAttachmentResponses(List<com.workpilot.pojo.dto.AgentDerivedAttachment> derivedAttachments) {
        if (derivedAttachments == null || derivedAttachments.isEmpty()) {
            return List.of();
        }
        return derivedAttachments.stream()
                .map(derived -> new AgentRunDerivedAttachmentResponse(
                        derived.fileName(),
                        derived.contentType(),
                        derived.modality(),
                        derived.objectKey(),
                        derived.source(),
                        derived.index(),
                        derived.timestampSeconds()
                ))
                .toList();
    }
    /** 将聊天附件元数据序列化为 JSON，供 agent_runs.attachments_json 持久化。 */
    private String toAttachmentsJson(List<AgentChatAttachment> attachments) {
        try {
            return objectMapper.writeValueAsString(toAttachmentResponses(attachments));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Agent 附件元数据序列化失败", error);
        }
    }

    /** 将 agent_runs.attachments_json 解析为附件元数据列表，解析失败时返回空列表。 */
    private List<AgentRunAttachmentResponse> parseAttachmentList(String rawJson, Long runId) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, ATTACHMENT_LIST_TYPE);
        } catch (JsonProcessingException error) {
            log.warn("Agent run 附件 JSON 解析失败，runId={}，异常类型={}", runId, error.getClass().getSimpleName());
            return List.of();
        }
    }
    /**
     * 将字符串列表序列化为 JSON，供 agent_runs 持久化 steps 和 citations。
     */
    private String toJson(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? List.of() : values);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Agent 运行结果序列化失败", error);
        }
    }

    /** 附件内容下载描述：包含已通过权限校验的 objectKey 和响应头元数据。 */
    public record AgentRunAttachmentContent(String fileName, String contentType, String objectKey) {
        public AgentRunAttachmentContent {
            fileName = fileName == null || fileName.isBlank() ? "attachment" : fileName;
            contentType = contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType;
            objectKey = objectKey == null ? "" : objectKey;
        }
    }
    /**
     * 将 agent_runs 记录转换为前端状态响应。
     */
    private AgentRunStatusResponse toStatusResponse(AgentRun run) {
        return new AgentRunStatusResponse(
                run.getId(),
                run.getConversationId(),
                run.getStatus(),
                run.getFinalAnswer(),
                parseStringList(run.getStepsJson(), run.getId(), "steps_json"),
                parseStringList(run.getCitationsJson(), run.getId(), "citations_json"),
                parseAttachmentList(run.getAttachmentsJson(), run.getId()),
                Boolean.TRUE.equals(run.getTicketSuggested()),
                run.getErrorMessage(),
                run.getCreatedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getUpdatedAt()
        );
    }

    /**
     * 将 JSON 字符串解析为字符串列表；空值返回空列表，解析失败时记录日志并返回空列表。
     */
    private List<String> parseStringList(String rawJson, Long runId, String fieldName) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);  // 解析为字符串列表
        } catch (JsonProcessingException error) {
            log.warn("Agent run JSON 字段解析失败，runId={}，field={}，异常类型={}", runId, fieldName, error.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * 生成短期 SSE 订阅 token。
     */
    private String createSseToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 校验并规范化当前用户名。
     */
    private String requireUsername(String currentUsername) {
        if (currentUsername == null || currentUsername.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUsername.trim();
    }

    private static class StreamRunAccumulator {
        private final List<String> steps = new java.util.ArrayList<>();
        private final StringBuilder answer = new StringBuilder();
        private AgentStreamCompletedEvent completedEvent;
        private AgentStreamHumanInterruptEvent humanInterruptEvent;

        /**
         * 创建空的流式运行累加器。
         */
        StreamRunAccumulator() {
        }

        /**
         * 创建带已有步骤的流式运行累加器，用于 resume 后保留中断前轨迹。
         */
        StreamRunAccumulator(List<String> initialSteps) {
            if (initialSteps != null) {
                steps.addAll(initialSteps);
            }
        }

        /**
         * 返回已收到的流式步骤列表。
         */
        List<String> steps() {
            return steps;
        }

        /**
         * 返回已拼接的回答增量。
         */
        StringBuilder answer() {
            return answer;
        }

        /**
         * 读取 ai-service completed 终态事件。
         */
        AgentStreamCompletedEvent completedEvent() {
            return completedEvent;
        }

        /**
         * 保存 ai-service completed 终态事件。
         */
        void completedEvent(AgentStreamCompletedEvent completedEvent) {
            this.completedEvent = completedEvent;
        }

        /**
         * 读取 ai-service human_interrupt 中断事件。
         */
        AgentStreamHumanInterruptEvent humanInterruptEvent() {
            return humanInterruptEvent;
        }

        /**
         * 保存 ai-service human_interrupt 中断事件。
         */
        void humanInterruptEvent(AgentStreamHumanInterruptEvent humanInterruptEvent) {
            this.humanInterruptEvent = humanInterruptEvent;
        }
    }

    private static class AgentStreamFailedException extends RuntimeException {
        /**
         * 创建 ai-service failed 事件对应的运行异常。
         */
        AgentStreamFailedException(String message) {
            super(message);
        }
    }
}
