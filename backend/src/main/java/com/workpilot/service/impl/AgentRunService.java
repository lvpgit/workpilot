package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.service.impl.AgentConversationService.AgentRunLock;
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

/**
 * Agent 异步运行任务服务：负责创建 run 记录和查询当前用户的 run 状态。
 */
@Service
@Slf4j
public class AgentRunService {
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_RUNNING = "RUNNING";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_FAILED = "FAILED";
    private static final int SSE_TOKEN_TTL_MINUTES = 10;
    private static final long SSE_TIMEOUT_MILLIS = 10 * 60 * 1000L;  // 10 分钟
    private static final long SSE_POLL_INTERVAL_MILLIS = 1000L;
    private static final long SSE_HEARTBEAT_INTERVAL_MILLIS = 15_000L;
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };

    private final AgentRunMapper agentRunMapper;
    private final AgentConversationService conversationService;
    private final AgentClient agentClient;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final TaskExecutor agentRunTaskExecutor;
    private final TaskExecutor agentRunSseTaskExecutor;

    public AgentRunService(
            AgentRunMapper agentRunMapper,
            AgentConversationService conversationService,
            AgentClient agentClient,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            @Qualifier("agentRunTaskExecutor") TaskExecutor agentRunTaskExecutor,
            @Qualifier("agentRunSseTaskExecutor") TaskExecutor agentRunSseTaskExecutor
    ) {
        this.agentRunMapper = agentRunMapper;
        this.conversationService = conversationService;
        this.agentClient = agentClient;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.agentRunTaskExecutor = agentRunTaskExecutor;
        this.agentRunSseTaskExecutor = agentRunSseTaskExecutor;
    }

    /** 创建 PENDING 状态的 Agent 异步运行任务，并返回后续 SSE 订阅所需的 token。 */
    public AgentRunSubmitResponse submitRun(AgentChatRequest request, String currentUsername) {
        // 检查会话状态，确保会话存在且属于当前用户
        AgentConversation conversation = conversationService.requireOwnedActiveConversation(
                request.conversationId(),
                currentUsername
        );
        // 获取会话运行锁，确保同一会话没有并发的运行任务
        AgentRunLock runLock = conversationService.acquireRunLock(conversation.getConversationId(), conversation.getOwnerUsername());

        AgentRun run = AgentRun.builder()
                .conversationId(conversation.getConversationId())
                .ownerUsername(conversation.getOwnerUsername())
                .userMessage(request.message())
                .status(STATUS_PENDING)
                .sseToken(createSseToken())
                .sseTokenExpiresAt(LocalDateTime.now().plusMinutes(SSE_TOKEN_TTL_MINUTES))
                .build();
        try {
            agentRunMapper.insertPending(run);
        } catch (RuntimeException error) {
            conversationService.releaseRunLock(runLock);
            throw error;
        }

        auditLogService.record(
                "提交 Agent 任务",
                "Agent 运行记录",
                String.valueOf(run.getId()),
                "提交 Agent 异步运行任务，会话 ID：%s".formatted(run.getConversationId())
        );
        try {
            // 通过后台线程池 在后台运行 Agent 任务，执行过程中更新数据库记录状态和结果（程序不会阻塞在这里）
            agentRunTaskExecutor.execute(() -> executeRun(run.getId(), run.getOwnerUsername(), runLock));
        } catch (RuntimeException error) {
            markRunFailed(run.getId(), run.getOwnerUsername(), error);
            conversationService.releaseRunLock(runLock);
            throw error;
        }
        return new AgentRunSubmitResponse(
                run.getId(),
                run.getConversationId(),
                run.getStatus(),
                run.getSseToken()
        );
    }

    /** 查询当前用户拥有的 Agent 异步运行任务状态。 */
    public AgentRunStatusResponse getRunStatus(Long runId, String currentUsername) {
        AgentRun run = agentRunMapper.findOwnedById(runId, requireUsername(currentUsername));
        if (run == null) {
            throw new ResponseStatusException(NOT_FOUND, "Agent 运行任务不存在");
        }
        return toStatusResponse(run);
    }

    /** 创建 Agent run 的 SSE 订阅连接，并按状态变化向前端推送事件。 */
    public SseEmitter openRunEvents(Long runId, String token) {
        AgentRun initialRun = requireRunBySseToken(runId, token);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        // 开始推送事件，在后台线程中持续推送事件到 前端
        agentRunSseTaskExecutor.execute(() -> streamRunEvents(emitter, initialRun));
        return emitter;
    }

    /** 在后台执行 Agent run，负责推进状态、保存最终结果并释放会话运行锁。 */
    private void executeRun(Long runId, String ownerUsername, AgentRunLock runLock) {
        try {
            agentRunMapper.markRunning(runId, ownerUsername);
            AgentRun run = agentRunMapper.findOwnedById(runId, ownerUsername);
            if (run == null) {
                throw new IllegalStateException("Agent 运行任务不存在");
            }
            AgentChatResponse response = agentClient.chat(new AgentChatRequest(
                    run.getConversationId(),
                    run.getUserMessage()
            ));
            conversationService.touchConversation(runLock.conversationId(), runLock.ownerUsername());
            agentRunMapper.markCompleted(
                    runId,
                    ownerUsername,
                    response.answer(),
                    toJson(response.steps()),
                    toJson(response.citations()),
                    response.ticketSuggested()
            );
            auditLogService.record(
                    "完成 Agent 任务",
                    "Agent 运行记录",
                    String.valueOf(runId),
                    "Agent 异步运行任务完成，会话 ID：%s".formatted(run.getConversationId())
            );
        } catch (RuntimeException error) {
            markRunFailed(runId, ownerUsername, error);
        } finally {
            conversationService.releaseRunLock(runLock);
        }
    }

    /** 将 Agent run 标记为失败，并记录可读错误信息。 */
    private void markRunFailed(Long runId, String ownerUsername, RuntimeException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            message = "Agent 运行失败：" + error.getClass().getSimpleName();
        }
        agentRunMapper.markFailed(runId, ownerUsername, message);
        log.warn(
                "Agent 异步运行失败，runId={}，异常类型={}，message={}",
                runId,
                error.getClass().getSimpleName(),
                message
        );
    }

    /** 持续读取 run 最新状态，将状态变化、步骤增量和最终结果转换为 SSE 事件。 */
    private void streamRunEvents(SseEmitter emitter, AgentRun initialRun) {
        Long runId = initialRun.getId();
        String token = initialRun.getSseToken();
        String lastStatus = null;
        int sentStepCount = 0;
        long lastHeartbeatAt = 0L;
        long eventId = 1L;
        try {
            while (true) {
                AgentRun run = loadRunBySseToken(runId, token);
                AgentRunStatusResponse status = toStatusResponse(run);

                if (!status.status().equals(lastStatus)) {
                    sendEvent(emitter, eventId++, "run_status", runStatusPayload(status));
                    if (STATUS_RUNNING.equals(status.status())) {
                        sendEvent(emitter, eventId++, "run_started", runStatusPayload(status));
                    }
                    lastStatus = status.status();
                }

                List<String> steps = status.steps();
                while (sentStepCount < steps.size()) {
                    sendEvent(emitter, eventId++, "step", stepPayload(runId, sentStepCount, steps.get(sentStepCount)));
                    sentStepCount++;
                }

                if (STATUS_COMPLETED.equals(status.status())) {
                    sendEvent(emitter, eventId, "completed", status);
                    emitter.complete();
                    return;
                }
                if (STATUS_FAILED.equals(status.status())) {
                    sendEvent(emitter, eventId, "failed", status);
                    emitter.complete();
                    return;
                }

                // 发送心跳事件，保持连接活跃
                long now = System.currentTimeMillis();
                if (now - lastHeartbeatAt >= SSE_HEARTBEAT_INTERVAL_MILLIS) {
                    sendEvent(emitter, eventId++, "heartbeat", runStatusPayload(status));
                    lastHeartbeatAt = now;
                }

                // 轮询间隔，避免 SSE 推送过快
                Thread.sleep(SSE_POLL_INTERVAL_MILLIS);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            emitter.completeWithError(error);
        } catch (RuntimeException | IOException error) {
            emitter.completeWithError(error);
        }
    }

    /** 校验 SSE token 并返回对应 run；token 不存在或过期时拒绝订阅。 */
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

    /** 按 runId 和 SSE token 读取 run；连接建立后复用该查询获取最新状态。 */
    private AgentRun loadRunBySseToken(Long runId, String token) {
        AgentRun run = agentRunMapper.findBySseToken(runId, token);
        if (run == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "SSE 订阅 token 无效");
        }
        return run;
    }

    /** 向 SSE 连接写入一个具名事件。 */
    private void sendEvent(SseEmitter emitter, long eventId, String eventName, Object payload) throws IOException {
        emitter.send(SseEmitter.event()
                .id(String.valueOf(eventId))
                .name(eventName)
                .data(payload));
    }

    /** 构建 run 状态事件载荷，供 run_status、run_started 和 heartbeat 复用。 */
    private Map<String, Object> runStatusPayload(AgentRunStatusResponse status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", status.runId());
        payload.put("conversationId", status.conversationId());
        payload.put("status", status.status());
        payload.put("updatedAt", status.updatedAt());
        return payload;
    }

    /** 构建单条执行步骤事件载荷。 */
    private Map<String, Object> stepPayload(Long runId, int stepIndex, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("index", stepIndex);
        payload.put("message", message);
        return payload;
    }

    /** 将字符串列表序列化为 JSON，供 agent_runs 持久化 steps 和 citations。 */
    private String toJson(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? List.of() : values);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Agent 运行结果序列化失败", error);
        }
    }

    /** 将 agent_runs 记录转换为前端状态响应。 */
    private AgentRunStatusResponse toStatusResponse(AgentRun run) {
        return new AgentRunStatusResponse(
                run.getId(),
                run.getConversationId(),
                run.getStatus(),
                run.getFinalAnswer(),
                parseStringList(run.getStepsJson(), run.getId(), "steps_json"),
                parseStringList(run.getCitationsJson(), run.getId(), "citations_json"),
                Boolean.TRUE.equals(run.getTicketSuggested()),
                run.getErrorMessage(),
                run.getCreatedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getUpdatedAt()
        );
    }

    /** 将 JSON 字符串解析为字符串列表；空值返回空列表，解析失败时记录日志并返回空列表。 */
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

    /** 生成短期 SSE 订阅 token。 */
    private String createSseToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 校验并规范化当前用户名。 */
    private String requireUsername(String currentUsername) {
        if (currentUsername == null || currentUsername.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUsername.trim();
    }
}
