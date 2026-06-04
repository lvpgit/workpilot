package com.workpilot.service.impl;

import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.pojo.entity.AgentConversation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
@Slf4j
public class AgentConversationService {
    private static final String STATUS_ACTIVE = "ACTIVE";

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

    /** 更新当前用户会话的最后活跃时间。 */
    public void touchConversation(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
        conversationMapper.touchActive(conversation.getConversationId(), conversation.getOwnerUsername());
    }

    /** 将当前用户会话标记为已删除，并尝试清理 ai-service 中对应的 checkpoint。 */
    public void deleteConversation(String conversationId, String currentUser) {
        AgentConversation conversation = requireOwnedActiveConversation(conversationId, currentUser);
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
}
