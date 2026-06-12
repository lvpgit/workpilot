package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeEmbedding;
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
            String embeddingText = buildEmbeddingText(chunk);
            KnowledgeEmbedding embedding = embeddingService.embedKnowledge(embeddingText);
            String vectorId = vectorStoreService.upsertKnowledgeChunk(document, chunk, embedding);
            chunkMapper.markIndexed(chunk.getId(), vectorId);
        }

        documentMapper.updateStatus(documentId, "INDEXED");
    }

    /**
     * 构造用于向量化的文本，将标题路径和正文合并，让向量召回能够利用章节语义。
     *
     * @param chunk 待索引的知识片段
     * @return 送入 embedding 模型的文本
     */
    private String buildEmbeddingText(KnowledgeChunk chunk) {
        String content = chunk.getContent() == null ? "" : chunk.getContent().trim();
        if (chunk.getHeadingPath() == null || chunk.getHeadingPath().isBlank()) {
            return content;
        }
        return "标题路径：" + chunk.getHeadingPath().trim() + "\n正文：" + content;
    }
}
