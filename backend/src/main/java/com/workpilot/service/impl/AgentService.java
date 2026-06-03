package com.workpilot.service.impl;

import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.entity.AgentRun;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Agent 业务编排层：调用 AI 服务并记录一次运行结果。
 */
@Service
@Slf4j
public class AgentService {
    private static final String STATUS_COMPLETED = "COMPLETED";

    private final AgentClient agentClient;
    private final AgentRunMapper agentRunMapper;
    private final AuditLogService auditLogService;

    // 构造器注入使依赖明确且便于单元测试。
    public AgentService(AgentClient agentClient,
                        AgentRunMapper agentRunMapper,
                        AuditLogService auditLogService) {
        this.agentClient = agentClient;
        this.agentRunMapper = agentRunMapper;
        this.auditLogService = auditLogService;
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        log.info("agent 请求参数: {}", request);

        AgentChatResponse response = agentClient.chat(request);
        // 将本次对话的关键结果落库，便于后续审计与追踪。

        AgentRun param = AgentRun.builder()
                .conversationId(request.conversationId())
                .userMessage(request.message())
                .finalAnswer(response.answer())
                .status(STATUS_COMPLETED)
                .build();
        agentRunMapper.insert(param);

        auditLogService.record(
                "Agent 对话",
                "Agent 运行记录",
                String.valueOf(param.getId()),
                "Agent 对话完成，会话 ID：%s".formatted(request.conversationId())
        );
        return response;
    }
}
