package com.workpilot.service;

import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeEmbedding;
import com.workpilot.pojo.vo.KnowledgeSearchResult;

import java.util.List;

public interface VectorStoreService {
    String upsertKnowledgeChunk(KnowledgeDocument document, KnowledgeChunk chunk, KnowledgeEmbedding embedding);

    List<KnowledgeSearchResult> searchKnowledgeChunks(List<Float> embedding, int limit);
}
