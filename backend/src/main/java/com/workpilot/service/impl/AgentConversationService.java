package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.entity.AgentConversation;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentRunHistoryResponse;
import com.workpilot.pojo.vo.AgentRunAttachmentResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
@Slf4j
public class AgentConversationService {
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final int RUN_LOCK_TTL_MINUTES = 10;
    private static final int HISTORY_RUN_DEFAULT_LIMIT = 50;
    private static final int HISTORY_RUN_MAX_LIMIT = 100;
    private static final int GENERATED_TITLE_MAX_CHARS = 30;

    private final AgentConversationMapper conversationMapper;
    private final AuditLogService auditLogService;
    private final AgentClient agentClient;
    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<AgentRunAttachmentResponse>> ATTACHMENT_LIST_TYPE = new TypeReference<>() {
    };

    public AgentConversationService(
            AgentConversationMapper conversationMapper,
            AuditLogService auditLogService,
            AgentClient agentClient,
            AgentRunMapper agentRunMapper,
            ObjectMapper objectMapper
    ) {
        this.conversationMapper = conversationMapper;
        this.auditLogService = auditLogService;
        this.agentClient = agentClient;
        this.agentRunMapper = agentRunMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 为当前用户创建一个新的 Agent 会话，并返回已落库的会话记录。
     */
    public AgentConversation createConversation(String currentUser) {
        String ownerUsername = requireUsername(currentUser);
        AgentConversation conversation = AgentConversation.builder()
                .conversationId(createConversationId())
                .ownerUsername(ownerUsername)
                .status(STATUS_ACTIVE)
                .build();
        conversationMapper.insert(conversation);

        auditLogService.record(
                "创建会话",
                "会话",
                conversation.getId().toString(),
                "创建 Agent 会话：%s".formatted(conversation.getConversationId())
        );
        return conversation;
    }

    /**
     * 查询当前用户仍处于 ACTIVE 状态的 Agent 会话列表。
     */
    public List<AgentConversation> listActiveConversations(String currentUser) {
        return conversationMapper.findActiveByOwner(requireUsername(currentUser));
    }

    /**
     * 列出当前用户的历史会话记录。
     */
    public List<AgentRunHistoryResponse> listHistoryRuns(String conversationId, String currentUser, int limit) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        int normalizedLimit = normalizeHistoryRunLimit(limit);
        List<AgentRun> agentRuns = agentRunMapper.listConversationRuns(
                conversation.getConversationId(),
                conversation.getOwnerUsername(),
                normalizedLimit
        );
        ArrayList<AgentRunHistoryResponse> agentRunHistoryResponses = new ArrayList<>();
        for (AgentRun agentRun : agentRuns) {
            agentRunHistoryResponses.add(
                    new AgentRunHistoryResponse(
                            agentRun.getId(),
                            agentRun.getConversationId(),
                            agentRun.getUserMessage(),
                            agentRun.getStatus(),
                            agentRun.getFinalAnswer(),
                            parseStringList(agentRun.getStepsJson(), agentRun.getId(), "steps_json"),
                            parseStringList(agentRun.getCitationsJson(), agentRun.getId(), "citations_json"),
                            parseAttachmentList(agentRun.getAttachmentsJson(), agentRun.getId()),
                            Boolean.TRUE.equals(agentRun.getTicketSuggested()),
                            agentRun.getErrorMessage(),
                            agentRun.getCreatedAt(),
                            agentRun.getStartedAt(),
                            agentRun.getFinishedAt(),
                            agentRun.getUpdatedAt()
                    )
            );
        }
        return agentRunHistoryResponses;
    }

    /**
     * 校验会话存在、未删除且归属于当前用户，校验通过时返回会话记录。
     */
    public AgentConversation requireOwnedActiveConversation(String conversationId, String currentUser) {
        String normalizedConversationId = requireConversationId(conversationId);
        String ownerUsername = requireUsername(currentUser);
        AgentConversation conversation = conversationMapper.findByConversationId(normalizedConversationId);
        if (conversation == null || !STATUS_ACTIVE.equalsIgnoreCase(conversation.getStatus())) {
            throw new ResponseStatusException(NOT_FOUND, "会话不存在或已删除");
        }
        if (!ownerUsername.equals(conversation.getOwnerUsername())) {
            throw new ResponseStatusException(FORBIDDEN, "无权访问该会话");
        }
        return conversation;
    }

    /**
     * 抢占当前用户会话的 Agent 运行锁，防止同一会话并发写入 LangGraph checkpoint。
     */
    public AgentRunLock acquireRunLock(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        String lockToken = UUID.randomUUID().toString();
        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(RUN_LOCK_TTL_MINUTES);
        int affectedRows = conversationMapper.acquireRunLock(
                conversation.getConversationId(),
                conversation.getOwnerUsername(),
                lockToken,
                expiresAt
        );
        if (affectedRows == 0) {
            throw new ResponseStatusException(CONFLICT, "当前会话正在处理中，请稍后再试");
        }
        return new AgentRunLock(conversation.getConversationId(), conversation.getOwnerUsername(), lockToken);
    }

    /**
     * 释放当前请求持有的 Agent 运行锁；释放失败只记录日志，避免覆盖主流程结果。
     */
    public void releaseRunLock(AgentRunLock lock) {
        if (lock == null) {
            return;
        }
        int affectedRows = conversationMapper.releaseRunLock(
                lock.conversationId(),
                lock.ownerUsername(),
                lock.token()
        );
        if (affectedRows == 0) {
            log.warn(
                    "Agent 会话运行锁释放失败，可能已过期或被其他请求接管，conversationId={}",
                    lock.conversationId()
            );
        }
    }

    /**
     * 更新当前用户会话的最后活跃时间。
     */
    public void touchConversation(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        conversationMapper.touchActive(conversation.getConversationId(), conversation.getOwnerUsername());
    }

    /**
     * 当会话还没有标题时，根据首次用户问题生成一个短标题。
     */
    public void fillConversationTitleIfBlank(String conversationId, String currentUser, String userMessage) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        if (conversation.getTitle() != null && !conversation.getTitle().isBlank()) {
            return;
        }
        String title = buildConversationTitle(userMessage);
        if (title.isBlank()) {
            return;
        }
        conversationMapper.fillTitleIfBlank(conversation.getConversationId(), conversation.getOwnerUsername(), title);
    }

    /**
     * 将当前用户会话标记为已删除，并尝试清理 ai-service 中对应的 checkpoint。
     */
    public void deleteConversation(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        if (isRunLockActive(conversation)) {
            throw new ResponseStatusException(CONFLICT, "当前会话正在处理中，请稍后删除");
        }
        conversationMapper.markDeleted(conversation.getConversationId(), conversation.getOwnerUsername());
        // 清理 ai-service 中对应的 redis checkpoint，清理失败不影响删除流程。
        boolean checkpointDeleted = agentClient.deleteCheckpoint(conversation.getConversationId());
        if (!checkpointDeleted) {
            log.warn(
                    "Agent 会话已软删除，但 checkpoint 清理失败，conversationId={}",
                    conversation.getConversationId()
            );
        }
        auditLogService.record(
                "删除会话",
                "会话",
                conversation.getConversationId(),
                "删除 Agent 会话：%s".formatted(conversation.getConversationId())
        );
    }

    /**
     * 判断会话运行锁是否仍在有效期内。
     */
    private boolean isRunLockActive(AgentConversation conversation) {
        if (!Boolean.TRUE.equals(conversation.getRunning())) {
            return false;
        }
        LocalDateTime expiresAt = conversation.getRunLockExpiresAt();
        return expiresAt == null || expiresAt.isAfter(LocalDateTime.now());
    }

    /**
     * 生成统一前缀的会话 ID，便于日志和 Redis checkpoint 中识别业务来源。
     */
    private String createConversationId() {
        return "conversation-%s".formatted(UUID.randomUUID());
    }

    /**
     * 校验并规范化当前用户名。
     */
    private String requireUsername(String currentUser) {
        if (currentUser == null || currentUser.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUser.trim();
    }

    /**
     * 校验并规范化会话 ID。
     */
    private String requireConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("会话 ID 不能为空");
        }
        return conversationId.trim();
    }

    /**
     * 将用户首条问题压缩为会话标题，避免会话列表只显示 ID。
     */
    private String buildConversationTitle(String userMessage) {
        if (userMessage == null || userMessage.isBlank()) {
            return "";
        }
        String normalized = userMessage.trim().replaceAll("\\s+", " ");
        if (normalized.length() <= GENERATED_TITLE_MAX_CHARS) {
            return normalized;
        }
        return normalized.substring(0, GENERATED_TITLE_MAX_CHARS) + "...";
    }

    /**
     * 规范化历史 run 查询条数，避免前端传入过小或过大的 limit。
     */
    private int normalizeHistoryRunLimit(int limit) {
        if (limit <= 0) {
            return HISTORY_RUN_DEFAULT_LIMIT;
        }
        return Math.min(limit, HISTORY_RUN_MAX_LIMIT);
    }

    /**
     * 将 agent_runs 中的 JSON 字符串解析为列表；空值或解析失败时返回空列表。
     */
    private List<String> parseStringList(String rawJson, Long runId, String fieldName) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);
        } catch (JsonProcessingException error) {
            log.warn("Agent 历史 run JSON 字段解析失败，runId={}，field={}，异常类型={}", runId, fieldName, error.getClass().getSimpleName());
            return List.of();
        }
    }


    /** 将 agent_runs.attachments_json 解析为附件元数据列表；空值或解析失败时返回空列表。 */
    private List<AgentRunAttachmentResponse> parseAttachmentList(String rawJson, Long runId) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, ATTACHMENT_LIST_TYPE);
        } catch (JsonProcessingException error) {
            log.warn("Agent 历史 run 附件 JSON 解析失败，runId={}，异常类型={}", runId, error.getClass().getSimpleName());
            return List.of();
        }
    }
    /**
     * Agent 运行锁凭证，用于确保释放锁时只释放当前请求持有的锁。
     */
    public record AgentRunLock(String conversationId, String ownerUsername, String token) {
    }
}
