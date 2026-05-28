package com.workpilot.service.impl;

import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * AI 服务客户端：负责 HTTP 调用与失败兜底。
 */
@Component
public class AgentClient {
    private final RestClient restClient;  // HTTP 客户端

    public AgentClient(@Value("${workpilot.ai-service-base-url}") String baseUrl) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        try {
            AiChatResponse response = restClient.post()
                    .uri("/agent/chat")
                    .body(Map.of(
                            "conversation_id", request.conversationId(),
                            "message", request.message()
                    ))
                    .retrieve()
                    .body(AiChatResponse.class);

            if (response == null) {
                return fallback(request);
            }
            return new AgentChatResponse(
                    response.conversation_id(),
                    response.answer(),
                    response.steps(),
                    response.citations(),
                    response.ticket_suggested()
            );
        } catch (RuntimeException ex) {
            // 网络波动或远端异常时返回可解释兜底，避免接口直接失败。
            return fallback(request);
        }
    }

    private AgentChatResponse fallback(AgentChatRequest request) {
        return new AgentChatResponse(
                request.conversationId(),
                "AI 服务暂时不可用，后端已返回兜底结果以保持会话可用。",
                List.of("接收用户消息", "调用 AI 服务失败", "返回后端兜底结果"),
                List.of(),
                true
        );
    }

    // 仅用于反序列化 ai-service 返回体，字段名与下游 JSON 保持一致。
    private record AiChatResponse(
            String conversation_id,
            String answer,
            List<String> steps,
            List<String> citations,
            boolean ticket_suggested
    ) {
    }
}
