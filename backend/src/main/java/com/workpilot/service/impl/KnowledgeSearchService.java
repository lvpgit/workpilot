package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static java.util.stream.Collectors.toMap;

@Service
public class KnowledgeSearchService {
    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;

    private final EmbeddingService embeddingService;
    private final VectorStoreService vectorStoreService;
    private final KnowledgeDocumentMapper documentMapper;

    public KnowledgeSearchService(EmbeddingService embeddingService,
                                  VectorStoreService vectorStoreService,
                                  KnowledgeDocumentMapper documentMapper) {
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
        this.documentMapper = documentMapper;
    }

    public List<KnowledgeSearchResult> search(String query) {
        return search(query, DEFAULT_LIMIT);
    }

    public List<KnowledgeSearchResult> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "检索问题不能为空");
        }

        List<Float> embedding = embeddingService.embed(query.trim());
        List<KnowledgeSearchResult> results = vectorStoreService.searchKnowledgeChunks(embedding, normalizeLimit(limit));
        return enrichDocumentInfo(results);
    }

    private List<KnowledgeSearchResult> enrichDocumentInfo(List<KnowledgeSearchResult> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        List<Long> documentIds = results.stream()
                .map(KnowledgeSearchResult::documentId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (documentIds.isEmpty()) {
            return results;
        }

        Map<Long, KnowledgeDocument> documents = documentMapper.findByIds(documentIds).stream()
                .collect(toMap(KnowledgeDocument::getId, Function.identity()));
        return results.stream()
                .map(result -> enrichDocumentInfo(result, documents.get(result.documentId())))
                .toList();
    }

    private KnowledgeSearchResult enrichDocumentInfo(KnowledgeSearchResult result, KnowledgeDocument document) {
        if (document == null) {
            return result;
        }
        return new KnowledgeSearchResult(
                result.documentId(),
                document.getTitle(),
                document.getFileName(),
                result.chunkId(),
                result.chunkIndex(),
                result.chunkType(),
                result.sectionTitle(),
                result.headingPath(),
                result.content(),
                result.charCount(),
                result.startOffset(),
                result.endOffset(),
                result.prevChunkIndex(),
                result.nextChunkIndex(),
                result.score()
        );
    }

    private int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
