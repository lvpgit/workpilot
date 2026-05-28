package com.workpilot.service;

import com.workpilot.pojo.entity.KnowledgeChunk;

import java.util.List;

public interface VectorStoreService {
    String upsertKnowledgeChunk(KnowledgeChunk chunk, List<Float> embedding);
}
