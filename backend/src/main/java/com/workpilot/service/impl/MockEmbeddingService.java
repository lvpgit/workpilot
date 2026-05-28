package com.workpilot.service.impl;

import com.workpilot.service.EmbeddingService;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

@Service
public class MockEmbeddingService implements EmbeddingService {
    public List<Float> embed(String text) {
        // 固定维度，例如 8 或 16
        // 根据文本 hash 生成稳定伪向量
        int dimension = 8;
        Float[] vector = new Float[dimension];
        for (int i = 0; i < dimension; i++) {
            vector[i] = (float) (text.hashCode() + i) / 1000; // 简单变换，保持稳定
        }
        return List.of(vector);
    }
}
