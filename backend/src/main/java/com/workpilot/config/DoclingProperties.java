package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Docling PDF 解析配置：控制本地 Docling CLI 的启用状态、执行超时和解析管线参数。
 */
@ConfigurationProperties(prefix = "workpilot.docling")
public record DoclingProperties(
        boolean enabled,
        String command,
        int timeoutSeconds,
        int documentTimeoutSeconds,
        String pipeline,
        String device,
        String artifactsPath,
        boolean ocr,
        boolean tables,
        boolean keepMarkdown,
        String markdownOutputDir,
        boolean fallbackToPdfBox
) {
    /**
     * 规范化配置默认值，保证未显式配置时仍能安全地保持 Docling 关闭和 PDFBox 兜底。
     */
    public DoclingProperties {
        command = command == null || command.isBlank() ? "docling" : command;
        timeoutSeconds = timeoutSeconds <= 0 ? 600 : timeoutSeconds;
        documentTimeoutSeconds = documentTimeoutSeconds <= 0 ? 300 : Math.min(documentTimeoutSeconds, timeoutSeconds);
        pipeline = pipeline == null || pipeline.isBlank() ? "standard" : pipeline;
        device = device == null || device.isBlank() ? "auto" : device;
        artifactsPath = artifactsPath == null ? "" : artifactsPath.trim();
        markdownOutputDir = markdownOutputDir == null || markdownOutputDir.isBlank()
                ? "uploads/docling-markdown-debug"
                : markdownOutputDir.trim();
    }
}
