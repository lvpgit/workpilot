package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.mapper.KnowledgeDocumentVersionMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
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
    private final KnowledgeDocumentVersionMapper versionMapper;

    public KnowledgeIndexService(KnowledgeChunkMapper chunkMapper,
                                 EmbeddingService embeddingService,
                                 VectorStoreService vectorStoreService,
                                 KnowledgeDocumentMapper documentMapper,
                                 KnowledgeDocumentVersionMapper versionMapper
    ) {
        this.chunkMapper = chunkMapper;
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
        this.documentMapper = documentMapper;
        this.versionMapper = versionMapper;
    }

    /**
     * 兼容旧入口：优先索引文档当前激活版本；若还没有激活版本，则索引最新版本。
     *
     * @param documentId 知识文档 ID
     */
    @Transactional
    public void index(Long documentId) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }
        KnowledgeDocument document = documentMapper.findById(documentId);
        if (document == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }
        Long versionId = document.getActiveVersionId();
        if (versionId == null) {
            List<KnowledgeDocumentVersion> versions = versionMapper.findByDocumentId(documentId);
            if (versions.isEmpty()) {
                throw new ResponseStatusException(BAD_REQUEST, "知识文档没有可索引版本");
            }
            versionId = versions.get(0).getId();
        }
        indexVersion(versionId);
    }

    /**
     * 索引指定文档版本，并在成功后将该版本设为当前激活版本。
     *
     * @param versionId 知识文档版本 ID
     */
    @Transactional
    public void indexVersion(Long versionId) {
        if (versionId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档版本 ID 不能为空");
        }
        KnowledgeDocumentVersion version = versionMapper.findById(versionId);
        if (version == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本不存在");
        }
        KnowledgeDocument document = documentMapper.findById(version.getDocumentId());
        if (document == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }

        versionMapper.updateStatus(versionId, "INDEXING");
        KnowledgeDocumentVersion indexingVersion = versionMapper.findById(versionId);
        List<KnowledgeChunk> chunks = chunkMapper.findPendingByDocumentVersionId(versionId);

        try {
            for (KnowledgeChunk chunk : chunks) {
                String embeddingText = buildEmbeddingText(chunk);
                KnowledgeEmbedding embedding = embeddingService.embedKnowledge(embeddingText);
                String vectorId = vectorStoreService.upsertKnowledgeChunk(document, indexingVersion, chunk, embedding);
                chunkMapper.markIndexed(chunk.getId(), vectorId);
            }

            versionMapper.markIndexed(versionId);
            documentMapper.activateVersion(document.getId(), versionId, "ACTIVE");
            versionMapper.archiveOtherVersions(document.getId(), versionId);
            vectorStoreService.activateDocumentVersion(document.getId(), versionId);
        } catch (RuntimeException error) {
            versionMapper.markIndexFailed(versionId, error.getMessage());
            documentMapper.updateStatus(document.getId(), "INDEX_FAILED");
            throw error;
        }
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
