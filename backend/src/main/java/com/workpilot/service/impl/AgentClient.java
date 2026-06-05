package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * AI 服务客户端：负责 HTTP 调用与失败兜底。
 */
@Component
@Slf4j
public class AgentClient {
    private final RestClient restClient;  // HTTP 客户端
    private final ObjectMapper objectMapper;

    @Autowired
    public AgentClient(@Qualifier("aiServiceRestClient") RestClient restClient) {
        this(restClient, new ObjectMapper());
    }

    public AgentClient(RestClient restClient, ObjectMapper objectMapper) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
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

    /** 调用 ai-service 的流式 Agent 接口，并将 SSE 事件逐条交给回调处理器。 */
    public void streamChat(AgentChatRequest request, AgentStreamEventHandler eventHandler) {
        try {
            restClient.post()
                    .uri("/agent/chat/stream")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(buildRequestBody(request))
                    .exchange((clientRequest, clientResponse) -> {
                        if (clientResponse.getStatusCode().isError()) {
                            String responseBody = new String(clientResponse.getBody().readAllBytes(), StandardCharsets.UTF_8);
                            throw new IllegalStateException("AI 服务流式调用失败，status=%s，responseBody=%s".formatted(
                                    clientResponse.getStatusCode(),
                                    responseBody
                            ));
                        }
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                                clientResponse.getBody(),
                                StandardCharsets.UTF_8
                        ))) {
                            parseSseStream(reader, eventHandler);
                        }
                        return null;
                    });
        } catch (RuntimeException error) {
            log.warn("AI 服务流式调用失败，异常类型={}", error.getClass().getSimpleName(), error);
            throw error;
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

    /** 解析标准 SSE 文本流，并按事件类型分发到业务处理器。 */
    private void parseSseStream(BufferedReader reader, AgentStreamEventHandler eventHandler) throws IOException {
        String eventName = "message";
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isBlank()) {
                dispatchSseEvent(eventName, data.toString(), eventHandler);
                eventName = "message";
                data.setLength(0);
                continue;
            }
            if (line.startsWith("event:")) {
                eventName = line.substring("event:".length()).trim();
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(line.substring("data:".length()).trim());
            }
        }
        if (!data.isEmpty()) {
            dispatchSseEvent(eventName, data.toString(), eventHandler);
        }
    }

    /** 将单条 ai-service SSE JSON 事件转换为强类型事件并触发对应回调。 */
    private void dispatchSseEvent(String eventName, String rawData, AgentStreamEventHandler eventHandler) {
        if (rawData == null || rawData.isBlank()) {
            return;
        }
        JsonNode data = parseJson(rawData);
        switch (eventName) {
            case "step" -> eventHandler.onStep(new AgentStreamStepEvent(
                    text(data, "conversation_id"),
                    text(data, "node"),
                    text(data, "message")
            ));
            case "answer_delta" -> eventHandler.onAnswerDelta(new AgentStreamDeltaEvent(
                    text(data, "conversation_id"),
                    text(data, "delta")
            ));
            case "completed" -> eventHandler.onCompleted(new AgentStreamCompletedEvent(
                    text(data, "conversation_id"),
                    text(data, "answer"),
                    stringList(data, "steps"),
                    stringList(data, "citations"),
                    data.path("ticket_suggested").asBoolean(false)
            ));
            case "failed" -> eventHandler.onFailed(new AgentStreamFailedEvent(
                    text(data, "conversation_id"),
                    text(data, "error"),
                    text(data, "message")
            ));
            default -> log.debug("忽略 ai-service 未识别 SSE 事件，eventName={}", eventName);
        }
    }

    /** 将 SSE data 字段解析为 JSON 对象。 */
    private JsonNode parseJson(String rawData) {
        try {
            return objectMapper.readTree(rawData);  // 解析为 JSON 对象
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("AI 服务 SSE 事件 JSON 解析失败", error);
        }
    }

    /** 从 JSON 对象读取文本字段，字段缺失时返回空字符串。 */
    private String text(JsonNode data, String fieldName) {
        JsonNode value = data.path(fieldName);
        return value.isMissingNode() || value.isNull() ? "" : value.asText();
    }

    /** 从 JSON 对象读取字符串数组字段，字段缺失或不是数组时返回空列表。 */
    private List<String> stringList(JsonNode data, String fieldName) {
        JsonNode value = data.path(fieldName);
        if (!value.isArray()) {
            return List.of();
        }
        return objectMapper.convertValue(value, objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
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

    /** ai-service 流式事件处理器，由 AgentRunService 用来接收实时步骤、回答增量和终态结果。 */
    public interface AgentStreamEventHandler {
        /** 处理 Agent 执行步骤事件。 */
        void onStep(AgentStreamStepEvent event);

        /** 处理回答文本增量事件。 */
        void onAnswerDelta(AgentStreamDeltaEvent event);

        /** 处理 Agent 成功完成事件。 */
        void onCompleted(AgentStreamCompletedEvent event);

        /** 处理 Agent 执行失败事件。 */
        void onFailed(AgentStreamFailedEvent event);
    }

    /** ai-service step SSE 事件。 */
    public record AgentStreamStepEvent(String conversationId, String node, String message) {
    }

    /** ai-service answer_delta SSE 事件。 */
    public record AgentStreamDeltaEvent(String conversationId, String delta) {
    }

    /** ai-service completed SSE 事件。 */
    public record AgentStreamCompletedEvent(
            String conversationId,
            String answer,
            List<String> steps,
            List<String> citations,
            boolean ticketSuggested
    ) {
    }

    /** ai-service failed SSE 事件。 */
    public record AgentStreamFailedEvent(String conversationId, String error, String message) {
    }
}
