package com.workpilot.service.impl;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import java.time.LocalDateTime;
import com.workpilot.service.impl.AgentConversationService.AgentRunLock;
import org.springframework.stereotype.Service;

/**
 * Agent 业务编排层：调用 AI 服务并记录一次运行结果。
 */
@Service
@RequiredArgsConstructor
public class AgentService {
    private final AgentClient agentClient;
    private final AgentRunMapper agentRunMapper;
    private final AuditLogService auditLogService;
    private final AgentConversationService conversationService;
    private final AgentToolGrantService grants;
    private final ObjectMapper json;

    /**
     * 同步对话也必须先有运行记录，工具才能在回答生成期间找到发起人。
     * @param request 会话与问题
     * @param session 由后端确认的当前身份
     * @return AI 服务回答
     */
    public AgentChatResponse chat(AgentChatRequest request, AuthSession session) {
        AgentRunLock runLock = conversationService.acquireRunLock(request.conversationId(), session.username());
        AgentRun param = AgentRun.builder()
                .conversationId(request.conversationId())
                .ownerUsername(runLock.ownerUsername())
                .ownerUserId(session.userId())
                .userMessage(request.message())
                .status("RUNNING")
                .startedAt(LocalDateTime.now())
                .build();
        try {
            agentRunMapper.insertPending(param);
            String grant = grants.issue(param.getId(), null);
            AgentChatResponse response;
            try {
                response = agentClient.chat(request, runLock.ownerUsername(), grant);
            } finally {
                grants.revoke(grant);
            }
            conversationService.touchConversation(runLock.conversationId(), runLock.ownerUsername());
            agentRunMapper.markCompleted(param.getId(), runLock.ownerUsername(), response.answer(),
                    json.valueToTree(response.steps()).toString(), json.valueToTree(response.citations()).toString(),
                    response.ticketSuggested());

            auditLogService.recordRun(AuditActor.agent(param), "Agent 对话", "COMPLETED");
            return response;
        } catch (RuntimeException error) {
            if (param.getId() != null) {
                agentRunMapper.markFailed(param.getId(), runLock.ownerUsername(), "同步对话执行失败");
                auditLogService.recordRun(AuditActor.agent(param), "Agent 对话失败", "FAILED");
            }
            throw error;
        } finally {
            conversationService.releaseRunLock(runLock);
        }
    }
}
