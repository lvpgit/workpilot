package com.workpilot.service;

import com.workpilot.pojo.vo.KnowledgeEmbedding;

import java.util.List;

public interface EmbeddingService {
    List<Float> embed(String text);

    /**
     * 为知识库索引生成 dense 和 sparse 两种向量。
     *
     * @param text 待索引文本
     * @return dense+sparse 向量
     */
    default KnowledgeEmbedding embedKnowledge(String text) {
        return new KnowledgeEmbedding(embed(text), null);
    }
}
