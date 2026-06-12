package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "workpilot.qdrant")
public record QdrantProperties(
        String host,
        int httpPort,
        int grpcPort,
        boolean useTls,
        String collection,
        int vectorSize
) {
}
