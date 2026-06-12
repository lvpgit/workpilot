package com.workpilot.service.impl;

import com.workpilot.pojo.vo.KnowledgeEmbedding;
import com.workpilot.service.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.List;

@Service
@Slf4j
@ConditionalOnProperty(prefix = "workpilot.embedding", name = "provider", havingValue = "ai-service")
public class AiServiceEmbeddingService implements EmbeddingService {
    private final RestClient restClient;

    public AiServiceEmbeddingService(@Qualifier("aiServiceRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public List<Float> embed(String text) {
        return embedKnowledge(text).dense();
    }

    /**
     * 向量化 文档，调用ai-service的知识向量化接口
     *
     * @param text 待向量化的文本
     * @return 向量化结果
     */
    @Override
    public KnowledgeEmbedding embedKnowledge(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("向量化文本不能为空");
        }
        try {
            KnowledgeEmbedding response = restClient.post()
                    .uri("/embeddings/knowledge")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("text", text))
                    .retrieve()
                    .body(KnowledgeEmbedding.class);
            if (response == null || response.dense() == null || response.sparse() == null) {
                throw new IllegalStateException("AI 服务向量化响应为空");
            }
            return response;
        } catch (RestClientResponseException error) {
            log.warn(
                    "AI 服务向量化调用失败，status={}，responseBody={}",
                    error.getStatusCode(),
                    error.getResponseBodyAsString()
            );
            throw new IllegalStateException("AI 服务向量化调用失败", error);
        }
    }
}
