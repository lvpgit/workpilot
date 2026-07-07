package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OCR 配置：控制图片附件、低文本 PDF 页 OCR 和 PDF Vision 页选择的处理参数。
 */
@ConfigurationProperties(prefix = "workpilot.ocr")
public record OcrProperties(
        boolean enabled,
        String command,
        String language,
        int timeoutSeconds,
        int maxChars,
        int pageSegMode,
        int minConfidence,
        int pdfPageMinTextChars,
        int pdfMaxOcrPages,
        int pdfRenderDpi,
        int pdfMaxVisionPages,
        double pdfSignificantImageAreaRatio
) {
    public OcrProperties {
        command = command == null || command.isBlank() ? "tesseract" : command;
        language = language == null || language.isBlank() ? "chi_sim+eng" : language;
        timeoutSeconds = timeoutSeconds <= 0 ? 10 : timeoutSeconds;
        maxChars = maxChars <= 0 ? 6_000 : maxChars;
        pageSegMode = pageSegMode <= 0 ? 11 : pageSegMode;
        minConfidence = minConfidence < 0 ? 50 : minConfidence;
        pdfPageMinTextChars = pdfPageMinTextChars <= 0 ? 50 : pdfPageMinTextChars;
        pdfMaxOcrPages = pdfMaxOcrPages <= 0 ? 5 : pdfMaxOcrPages;
        pdfRenderDpi = pdfRenderDpi <= 0 ? 200 : pdfRenderDpi;
        pdfMaxVisionPages = pdfMaxVisionPages <= 0 ? 5 : pdfMaxVisionPages;
        pdfSignificantImageAreaRatio = pdfSignificantImageAreaRatio <= 0D ? 0.10D : pdfSignificantImageAreaRatio;
    }
}