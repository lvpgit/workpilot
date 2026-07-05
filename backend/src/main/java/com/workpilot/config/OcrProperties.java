package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OCR 配置：控制聊天图片附件是否启用本地 OCR 以及 tesseract 调用参数。
 */
@ConfigurationProperties(prefix = "workpilot.ocr")
public record OcrProperties(
        boolean enabled,
        String command,
        String language,
        int timeoutSeconds,
        int maxChars,
        int pageSegMode,
        int minConfidence
) {
    public OcrProperties {
        command = command == null || command.isBlank() ? "tesseract" : command;
        language = language == null || language.isBlank() ? "chi_sim+eng" : language;
        timeoutSeconds = timeoutSeconds <= 0 ? 10 : timeoutSeconds;
        maxChars = maxChars <= 0 ? 6_000 : maxChars;
        pageSegMode = pageSegMode <= 0 ? 11 : pageSegMode;
        minConfidence = minConfidence < 0 ? 50 : minConfidence;
    }
}