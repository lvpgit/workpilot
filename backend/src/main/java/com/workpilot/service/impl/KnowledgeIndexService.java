package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
public class KnowledgeIndexService {

    private final KnowledgeChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;
    private final VectorStoreService vectorStoreService;
    private final KnowledgeDocumentMapper documentMapper;

    public KnowledgeIndexService(KnowledgeChunkMapper chunkMapper,
                                 EmbeddingService embeddingService,
                                 VectorStoreService vectorStoreService,
                                 KnowledgeDocumentMapper documentMapper
    ) {
        this.chunkMapper = chunkMapper;
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
        this.documentMapper = documentMapper;
    }

    @Transactional
    public void index(Long documentId) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }

        List<KnowledgeChunk> chunks = chunkMapper.findPendingByDocumentId(documentId);
        KnowledgeDocument document = documentMapper.findById(documentId);
        if (document == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }

        for (KnowledgeChunk chunk : chunks) {
            //todo 1. embedding每个 chunk
            List<Float> embedding = embeddingService.embed(chunk.getContent());
            // todo 2. 存储向量
            String vectorId = vectorStoreService.upsertKnowledgeChunk(document, chunk, embedding);
            // todo 3. 更新 chunk 状态
            chunkMapper.markIndexed(chunk.getId(), vectorId);
        }

        // todo 4.更新所属文档状态
        documentMapper.updateStatus(documentId, "INDEXED");
    }
}
