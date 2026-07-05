package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ASR 配置：控制聊天音频附件是否启用转写，以及 OpenAI-compatible transcription 调用参数。
 */
@ConfigurationProperties(prefix = "workpilot.asr")
public record AsrProperties(
        boolean enabled,
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSeconds,
        int maxChars
) {
    public AsrProperties {
        provider = provider == null || provider.isBlank() ? "openai-compatible" : provider;
        baseUrl = baseUrl == null ? "" : baseUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();
        model = model == null || model.isBlank() ? "whisper-1" : model;
        timeoutSeconds = timeoutSeconds <= 0 ? 60 : timeoutSeconds;
        maxChars = maxChars <= 0 ? 12_000 : maxChars;
    }
}