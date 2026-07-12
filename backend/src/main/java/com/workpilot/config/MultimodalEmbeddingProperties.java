package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 多模态 embedding 配置：控制图片/页面图/视频帧是否写入独立图文向量库。
 */
@ConfigurationProperties(prefix = "workpilot.multimodal-embedding")
public record MultimodalEmbeddingProperties(
        boolean enabled,
        String collection,
        int vectorSize
) {
    public MultimodalEmbeddingProperties {
        collection = collection == null || collection.isBlank() ? "workpilot_multimodal_assets" : collection;
        vectorSize = vectorSize <= 0 ? 1024 : vectorSize;
    }
}
