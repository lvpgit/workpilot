package com.workpilot.service.impl;

import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
public class KnowledgeSearchService {
    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;

    private final EmbeddingService embeddingService;
    private final VectorStoreService vectorStoreService;

    public KnowledgeSearchService(EmbeddingService embeddingService, VectorStoreService vectorStoreService) {
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
    }

    public List<KnowledgeSearchResult> search(String query) {
        return search(query, DEFAULT_LIMIT);
    }

    public List<KnowledgeSearchResult> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "检索问题不能为空");
        }

        List<Float> embedding = embeddingService.embed(query.trim());
        return vectorStoreService.searchKnowledgeChunks(embedding, normalizeLimit(limit));
    }

    private int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
