package com.workpilot.service.impl;

import com.openai.client.OpenAIClientAsync;
import com.openai.models.embeddings.CreateEmbeddingResponse;
import com.openai.models.embeddings.Embedding;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.workpilot.config.EmbeddingModelProperties;
import com.workpilot.service.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "workpilot.embedding", name = "provider", havingValue = "openai")
public class OpenAiEmbeddingService implements EmbeddingService {
    private final OpenAIClientAsync embeddingClient;
    private final EmbeddingModelProperties properties;

    public OpenAiEmbeddingService(@Qualifier("embeddingClient") OpenAIClientAsync embeddingClient,
                                  EmbeddingModelProperties properties) {
        this.embeddingClient = embeddingClient;
        this.properties = properties;
    }

    @Override
    public List<Float> embed(String text) {
        log.info("调用 OpenAI Embedding API，文本长度：{}", text == null ? 0 : text.length());
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("向量化文本不能为空");
        }
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new IllegalStateException("OpenAI Embedding API Key 不能为空");
        }

        EmbeddingCreateParams params = EmbeddingCreateParams.builder()
                .input(text.trim())
                .model(properties.model())
                .build();

        CreateEmbeddingResponse response = embeddingClient.sync().embeddings().create(params);

        if (response.data().isEmpty()) {
            throw new IllegalStateException("OpenAI Embedding 返回结果为空");
        }

        List<Float> embedding = response.data().stream()
                .min(Comparator.comparingLong(Embedding::index))
                .map(Embedding::embedding)
                .orElseThrow(() -> new IllegalStateException("OpenAI Embedding 返回向量为空"));

        log.info("OpenAI Embedding API 返回向量长度：{}", embedding.size());
        if (embedding.isEmpty()) {
            throw new IllegalStateException("OpenAI Embedding 返回向量为空");
        }
        return embedding;
    }
}
