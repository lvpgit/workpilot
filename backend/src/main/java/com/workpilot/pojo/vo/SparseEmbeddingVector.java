package com.workpilot.pojo.vo;

import java.util.List;

public record SparseEmbeddingVector(
        List<Integer> indices,
        List<Float> values
) {
}
