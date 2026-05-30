package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "workpilot.rag")
public record RagProperties(String searchLocation) {
    public boolean searchInAiService() {
        return "ai-service".equalsIgnoreCase(searchLocation);
    }
}
