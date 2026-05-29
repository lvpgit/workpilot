package com.workpilot.service.impl;

import com.workpilot.config.QdrantProperties;
import com.workpilot.service.EmbeddingService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@ConditionalOnProperty(prefix = "workpilot.embedding", name = "provider", havingValue = "mock", matchIfMissing = true)  // 当配置文件中的 workpilot.embedding.provider 属性值为 mock 时启用
public class MockEmbeddingService implements EmbeddingService {
    private final int dimension;

    public MockEmbeddingService(QdrantProperties properties) {
        this.dimension = properties.vectorSize();
    }

    public List<Float> embed(String text) {
        Float[] vector = new Float[dimension];
        for (int i = 0; i < dimension; i++) {
            vector[i] = (float) (text.hashCode() + i) / 1000;
        }
        return List.of(vector);
    }
}
