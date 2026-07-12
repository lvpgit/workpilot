package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Vision summary 配置：控制图片、PDF 页面图和视频关键帧是否生成可持久化视觉摘要。
 */
@ConfigurationProperties(prefix = "workpilot.vision-summary")
public record VisionSummaryProperties(
        boolean enabled,
        int maxChars
) {
    public VisionSummaryProperties {
        maxChars = maxChars <= 0 ? 1200 : maxChars;
    }
}
