package com.workpilot.pojo.vo;

import java.util.List;

public record KnowledgeEmbedding(
        List<Float> dense,
        SparseEmbeddingVector sparse
) {
}
