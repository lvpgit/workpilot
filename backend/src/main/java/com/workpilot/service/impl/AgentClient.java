package com.workpilot.service.impl;

import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 服务客户端：负责 HTTP 调用与失败兜底。
 */
@Component
@Slf4j
public class AgentClient {
    private final RestClient restClient;  // HTTP 客户端

    public AgentClient(@Qualifier("aiServiceRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        try {
            AiChatResponse response = restClient.post()
                    .uri("/agent/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(buildRequestBody(request))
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
        } catch (RestClientResponseException ex) {
            log.warn(
                    "AI 服务调用失败，status={}，responseBody={}",
                    ex.getStatusCode(),
                    ex.getResponseBodyAsString()
            );
            return fallback(request);
        } catch (RuntimeException ex) {
            // 网络波动或远端异常时返回可解释兜底，避免接口直接失败。
            log.warn("AI 服务调用失败，异常类型={}", ex.getClass().getSimpleName(), ex);
            return fallback(request);
        }
    }

    /** 删除 ai-service 中指定会话的 LangGraph checkpoint thread。 */
    public boolean deleteCheckpoint(String conversationId) {
        try {
            restClient.delete()
                    .uri("/agent/checkpoints/{conversationId}", conversationId)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientResponseException ex) {
            log.warn(
                    "AI 服务 checkpoint 删除失败，conversationId={}，status={}，responseBody={}",
                    conversationId,
                    ex.getStatusCode(),
                    ex.getResponseBodyAsString()
            );
            return false;
        } catch (RuntimeException ex) {
            log.warn(
                    "AI 服务 checkpoint 删除失败，conversationId={}，异常类型={}",
                    conversationId,
                    ex.getClass().getSimpleName(),
                    ex
            );
            return false;
        }
    }

    private Map<String, Object> buildRequestBody(AgentChatRequest request) {
        Map<String, Object> body = new HashMap<>();
        body.put("conversation_id", request.conversationId());
        body.put("message", request.message());
        return body;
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
