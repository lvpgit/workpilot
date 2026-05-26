package com.workpilot.module.agent;

import org.springframework.stereotype.Service;

/** Agent 业务编排层：调用 AI 服务并记录一次运行结果。 */
@Service
public class AgentService {
    private static final String STATUS_COMPLETED = "COMPLETED";

    private final AgentClient agentClient;
    private final AgentRunMapper agentRunMapper;

    // 构造器注入使依赖明确且便于单元测试。
    public AgentService(AgentClient agentClient, AgentRunMapper agentRunMapper) {
        this.agentClient = agentClient;
        this.agentRunMapper = agentRunMapper;
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        AgentChatResponse response = agentClient.chat(request);
        // 将本次对话的关键结果落库，便于后续审计与追踪。
        agentRunMapper.insert(new AgentRunInsertParam(
                request.conversationId(),
                request.message(),
                response.answer(),
                STATUS_COMPLETED
        ));
        return response;
    }
}
