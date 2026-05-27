package com.workpilot.service;

import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.LoginResponse;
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
                "AI service is not available yet. The backend fallback kept the conversation alive.",
                List.of("received user message", "ai-service call failed", "returned backend fallback"),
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
