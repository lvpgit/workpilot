package com.workpilot.service.impl;

import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.pojo.entity.AgentConversation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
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

    private final AgentConversationMapper conversationMapper;
    private final AuditLogService auditLogService;
    private final AgentClient agentClient;

    public AgentConversationService(
            AgentConversationMapper conversationMapper,
            AuditLogService auditLogService,
            AgentClient agentClient
    ) {
        this.conversationMapper = conversationMapper;
        this.auditLogService = auditLogService;
        this.agentClient = agentClient;
    }

    /** 为当前用户创建一个新的 Agent 会话，并返回已落库的会话记录。 */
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

    /** 查询当前用户仍处于 ACTIVE 状态的 Agent 会话列表。 */
    public List<AgentConversation> listActiveConversations(String currentUser) {
        return conversationMapper.findActiveByOwner(requireUsername(currentUser));
    }

    /** 校验会话存在、未删除且归属于当前用户，校验通过时返回会话记录。 */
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

    /** 抢占当前用户会话的 Agent 运行锁，防止同一会话并发写入 LangGraph checkpoint。 */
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

    /** 释放当前请求持有的 Agent 运行锁；释放失败只记录日志，避免覆盖主流程结果。 */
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

    /** 更新当前用户会话的最后活跃时间。 */
    public void touchConversation(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        conversationMapper.touchActive(conversation.getConversationId(), conversation.getOwnerUsername());
    }

    /** 将当前用户会话标记为已删除，并尝试清理 ai-service 中对应的 checkpoint。 */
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

    /** 判断会话运行锁是否仍在有效期内。 */
    private boolean isRunLockActive(AgentConversation conversation) {
        if (!Boolean.TRUE.equals(conversation.getRunning())) {
            return false;
        }
        LocalDateTime expiresAt = conversation.getRunLockExpiresAt();
        return expiresAt == null || expiresAt.isAfter(LocalDateTime.now());
    }

    /** 生成统一前缀的会话 ID，便于日志和 Redis checkpoint 中识别业务来源。 */
    private String createConversationId() {
        return "conversation-%s".formatted(UUID.randomUUID());
    }

    /** 校验并规范化当前用户名。 */
    private String requireUsername(String currentUser) {
        if (currentUser == null || currentUser.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUser.trim();
    }

    /** 校验并规范化会话 ID。 */
    private String requireConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("会话 ID 不能为空");
        }
        return conversationId.trim();
    }

    /** Agent 运行锁凭证，用于确保释放锁时只释放当前请求持有的锁。 */
    public record AgentRunLock(String conversationId, String ownerUsername, String token) {
    }
}
