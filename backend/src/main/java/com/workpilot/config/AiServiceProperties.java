package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "workpilot")
public record AiServiceProperties(String aiServiceBaseUrl) {
}
