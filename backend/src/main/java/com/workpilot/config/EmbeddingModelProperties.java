package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "workpilot.embedding")
public record EmbeddingModelProperties(
        String provider,
        String model,
        String apiKey,
        String baseUrl
) {
}
