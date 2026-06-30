package com.workpilot.service;

import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.pojo.vo.KnowledgeEmbedding;
import com.workpilot.pojo.vo.KnowledgeSearchResult;

import java.util.List;

public interface VectorStoreService {
    /**
     * 将指定文档版本的知识片段写入向量库。
     *
     * @param document  知识文档主记录
     * @param version   知识文档版本记录
     * @param chunk     知识片段
     * @param embedding dense+sparse 向量
     * @return 向量库 point id
     */
    String upsertKnowledgeChunk(KnowledgeDocument document, KnowledgeDocumentVersion version, KnowledgeChunk chunk, KnowledgeEmbedding embedding);

    /**
     * 将指定文档版本标记为向量库中的当前激活版本。
     *
     * @param documentId      知识文档 ID
     * @param activeVersionId 激活版本 ID
     */
    void activateDocumentVersion(Long documentId, Long activeVersionId);

    /**
     * 将指定文档的全部向量标记为不可检索。
     *
     * @param documentId     知识文档 ID
     * @param documentStatus 写入向量 payload 的文档状态
     */
    void deactivateDocument(Long documentId, String documentStatus);

    /**
     * 将指定文档的全部向量标记为已删除。
     *
     * @param documentId 知识文档 ID
     */
    void deleteDocument(Long documentId);


    /**
     * 从向量库物理删除指定文档的全部 point。
     *
     * @param documentId 知识文档 ID
     */
    void purgeDocument(Long documentId);

    /**
     * 从向量库物理删除指定文档版本的全部 point。
     *
     * @param documentVersionId 知识文档版本 ID
     */
    void purgeDocumentVersion(Long documentVersionId);
    /**
     * 执行知识片段向量检索，当前仅返回激活版本结果。
     *
     * @param embedding 查询向量
     * @param limit     返回数量
     * @return 检索结果
     */
    List<KnowledgeSearchResult> searchKnowledgeChunks(List<Float> embedding, int limit);
}
