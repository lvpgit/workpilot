package com.workpilot.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.config.QdrantProperties;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.pojo.vo.KnowledgeEmbedding;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.pojo.vo.SparseEmbeddingVector;
import com.workpilot.service.VectorStoreService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class VectorStoreServiceImpl implements VectorStoreService {
    private static final String DENSE_VECTOR_NAME = "dense";
    private static final String SPARSE_VECTOR_NAME = "sparse";

    private final RestClient qdrantRestClient;
    private final ObjectMapper objectMapper;
    private final String collectionName;
    private final int vectorSize;
    private final AtomicBoolean collectionReady = new AtomicBoolean(false);
    private final Object collectionLock = new Object();

    public VectorStoreServiceImpl(@Qualifier("qdrantRestClient") RestClient qdrantRestClient,
                                  QdrantProperties properties,
                                  ObjectMapper objectMapper) {
        this.qdrantRestClient = qdrantRestClient;
        this.objectMapper = objectMapper;
        this.collectionName = properties.collection();
        this.vectorSize = properties.vectorSize();
    }

    /**
     * 向量检索，保留给后端兼容路径使用；当前主检索链路已迁移到 ai-service。
     *
     * @param embedding 查询 dense 向量
     * @param limit     返回数量
     * @return 仅包含当前激活版本的检索结果
     */
    @Override
    public List<KnowledgeSearchResult> searchKnowledgeChunks(List<Float> embedding, int limit) {
        validateEmbedding(embedding);
        if (limit <= 0) {
            throw new IllegalArgumentException("检索数量必须大于 0");
        }

        try {
            ensureCollection();
            JsonNode response = qdrantRestClient.post()
                    .uri("/collections/{collection}/points/query", collectionName)
                    .body(Map.of(
                            "query", embedding,
                            "using", DENSE_VECTOR_NAME,
                            "filter", activeVersionFilter(),
                            "with_payload", true,
                            "limit", limit
                    ))
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode points = response == null ? objectMapper.createArrayNode() : response.path("result").path("points");
            List<JsonNode> pointNodes = objectMapper.convertValue(
                    points,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, JsonNode.class)
            );
            return pointNodes.stream()
                    .map(this::toSearchResult)
                    .toList();
        } catch (RuntimeException e) {
            throw new IllegalStateException("检索 Qdrant 失败", e);
        }
    }

    /**
     * 写入指定文档版本的知识片段向量和检索 payload。
     *
     * @param document  知识文档主记录
     * @param version   知识文档版本记录
     * @param chunk     当前版本切分出的知识片段
     * @param embedding dense+sparse 向量
     * @return Qdrant point id
     */
    @Override
    public String upsertKnowledgeChunk(KnowledgeDocument document, KnowledgeDocumentVersion version, KnowledgeChunk chunk, KnowledgeEmbedding embedding) {
        validate(document, version, chunk, embedding);
        UUID vectorUuid = buildVectorUuid(chunk.getId());

        try {
            ensureCollection();
            Map<String, Object> point = Map.of(
                    "id", vectorUuid.toString(),
                    "vector", Map.of(
                            DENSE_VECTOR_NAME, embedding.dense(),
                            SPARSE_VECTOR_NAME, Map.of(
                                    "indices", embedding.sparse().indices(),
                                    "values", embedding.sparse().values()
                            )
                    ),
                    "payload", buildPayload(document, version, chunk)
            );
            qdrantRestClient.put()
                    .uri("/collections/{collection}/points?wait=true", collectionName)
                    .body(Map.of("points", List.of(point)))
                    .retrieve()
                    .toBodilessEntity();
            return vectorUuid.toString();
        } catch (RuntimeException e) {
            throw new IllegalStateException("写入 Qdrant 失败", e);
        }
    }

    /**
     * 将一个文档的所有旧版本向量标记为非激活，并把指定版本标记为当前可检索版本。
     *
     * @param documentId       知识文档 ID
     * @param activeVersionId  当前激活版本 ID
     */
    @Override
    public void activateDocumentVersion(Long documentId, Long activeVersionId) {
        if (documentId == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
        }
        if (activeVersionId == null) {
            throw new IllegalArgumentException("知识文档版本 ID 不能为空");
        }

        try {
            ensureCollection();
            updatePayloadByDocumentId(documentId, Map.of("isActiveVersion", false));
            updatePayloadByDocumentVersionId(activeVersionId, Map.of(
                    "isActiveVersion", true,
                    "documentStatus", "ACTIVE",
                    "versionStatus", "INDEXED"
            ));
        } catch (RuntimeException e) {
            throw new IllegalStateException("激活 Qdrant 文档版本失败", e);
        }
    }


    /**
     * 将指定文档下全部向量标记为不可检索，用于文档停用。
     *
     * @param documentId     知识文档 ID
     * @param documentStatus 写入向量 payload 的文档状态
     */
    @Override
    public void deactivateDocument(Long documentId, String documentStatus) {
        if (documentId == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
        }
        if (documentStatus == null || documentStatus.isBlank()) {
            throw new IllegalArgumentException("知识文档状态不能为空");
        }

        try {
            ensureCollection();
            updatePayloadByDocumentId(documentId, Map.of(
                    "isActiveVersion", false,
                    "documentStatus", documentStatus
            ));
        } catch (RuntimeException e) {
            throw new IllegalStateException("停用 Qdrant 知识文档失败", e);
        }
    }

    /**
     * 将指定文档下全部向量标记为已删除，用于文档软删除后的检索隔离。
     *
     * @param documentId 知识文档 ID
     */
    @Override
    public void deleteDocument(Long documentId) {
        if (documentId == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
        }

        try {
            ensureCollection();
            updatePayloadByDocumentId(documentId, Map.of(
                    "isActiveVersion", false,
                    "documentStatus", "DELETED",
                    "versionStatus", "DELETED"
            ));
        } catch (RuntimeException e) {
            throw new IllegalStateException("删除 Qdrant 知识文档失败", e);
        }
    }


    /**
     * 从 Qdrant 物理删除指定文档的全部 point。
     *
     * @param documentId 知识文档 ID
     */
    @Override
    public void purgeDocument(Long documentId) {
        if (documentId == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
        }
        try {
            ensureCollection();
            deletePoints(Map.of("must", List.of(matchCondition("documentId", documentId))));
        } catch (RuntimeException e) {
            throw new IllegalStateException("物理删除 Qdrant 知识文档失败", e);
        }
    }

    /**
     * 从 Qdrant 物理删除指定文档版本的全部 point。
     *
     * @param documentVersionId 知识文档版本 ID
     */
    @Override
    public void purgeDocumentVersion(Long documentVersionId) {
        if (documentVersionId == null) {
            throw new IllegalArgumentException("知识文档版本 ID 不能为空");
        }
        try {
            ensureCollection();
            deletePoints(Map.of("must", List.of(matchCondition("documentVersionId", documentVersionId))));
        } catch (RuntimeException e) {
            throw new IllegalStateException("物理删除 Qdrant 知识文档版本失败", e);
        }
    }
    private void ensureCollection() {
        if (collectionReady.get()) {
            return;
        }
        synchronized (collectionLock) {
            if (collectionReady.get()) {
                return;
            }
            if (!collectionExists()) {
                qdrantRestClient.put()
                        .uri("/collections/{collection}", collectionName)
                        .body(Map.of(
                                "vectors", Map.of(
                                        DENSE_VECTOR_NAME, Map.of(
                                                "size", vectorSize,
                                                "distance", "Cosine"
                                        )
                                ),
                                "sparse_vectors", Map.of(
                                        SPARSE_VECTOR_NAME, Map.of("modifier", "idf")
                                )
                        ))
                        .retrieve()
                        .toBodilessEntity();
            }
            collectionReady.set(true);
        }
    }

    private boolean collectionExists() {
        try {
            qdrantRestClient.get()
                    .uri("/collections/{collection}", collectionName)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 404) {
                return false;
            }
            throw error;
        }
    }

    private void validate(KnowledgeDocument document, KnowledgeDocumentVersion version, KnowledgeChunk chunk, KnowledgeEmbedding embedding) {
        if (document == null) {
            throw new IllegalArgumentException("知识文档不能为空");
        }
        if (document.getId() == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
        }
        if (document.getTitle() == null || document.getTitle().isBlank()) {
            throw new IllegalArgumentException("知识文档标题不能为空");
        }
        if (version == null) {
            throw new IllegalArgumentException("知识文档版本不能为空");
        }
        if (version.getId() == null) {
            throw new IllegalArgumentException("知识文档版本 ID 不能为空");
        }
        if (!Objects.equals(document.getId(), version.getDocumentId())) {
            throw new IllegalArgumentException("知识文档版本不属于当前文档");
        }
        if (chunk == null) {
            throw new IllegalArgumentException("知识片段不能为空");
        }
        if (chunk.getId() == null) {
            throw new IllegalArgumentException("知识片段 ID 不能为空");
        }
        if (!Objects.equals(document.getId(), chunk.getDocumentId())) {
            throw new IllegalArgumentException("知识片段不属于当前文档");
        }
        if (!Objects.equals(version.getId(), chunk.getDocumentVersionId())) {
            throw new IllegalArgumentException("知识片段不属于当前文档版本");
        }
        if (chunk.getChunkIndex() == null) {
            throw new IllegalArgumentException("知识片段序号不能为空");
        }
        if (chunk.getContent() == null || chunk.getContent().isBlank()) {
            throw new IllegalArgumentException("知识片段内容不能为空");
        }
        if (chunk.getCharCount() == null) {
            throw new IllegalArgumentException("知识片段字符数不能为空");
        }
        if (embedding == null) {
            throw new IllegalArgumentException("知识向量不能为空");
        }
        validateEmbedding(embedding.dense());
        validateSparseEmbedding(embedding.sparse());
    }

    private void validateEmbedding(List<Float> embedding) {
        if (embedding == null) {
            throw new IllegalArgumentException("向量不能为空");
        }
        if (embedding.size() != vectorSize) {
            throw new IllegalArgumentException("向量维度不正确，期望 %d，实际 %d".formatted(vectorSize, embedding.size()));
        }
    }

    private void validateSparseEmbedding(SparseEmbeddingVector embedding) {
        if (embedding == null) {
            throw new IllegalArgumentException("稀疏向量不能为空");
        }
        if (embedding.indices() == null || embedding.values() == null) {
            throw new IllegalArgumentException("稀疏向量维度和值不能为空");
        }
        if (embedding.indices().isEmpty() || embedding.values().isEmpty()) {
            throw new IllegalArgumentException("稀疏向量不能为空");
        }
        if (embedding.indices().size() != embedding.values().size()) {
            throw new IllegalArgumentException("稀疏向量维度和值数量不一致");
        }
    }

    private KnowledgeSearchResult toSearchResult(JsonNode point) {
        JsonNode payload = point.path("payload");
        return new KnowledgeSearchResult(
                toLong(payload.path("documentId")),
                null,
                null,
                toLong(payload.path("chunkId")),
                toInteger(payload.path("chunkIndex")),
                toText(payload.path("chunkType")),
                toText(payload.path("sectionTitle")),
                toText(payload.path("headingPath")),
                toText(payload.path("content")),
                toInteger(payload.path("charCount")),
                toInteger(payload.path("startOffset")),
                toInteger(payload.path("endOffset")),
                toInteger(payload.path("prevChunkIndex")),
                toInteger(payload.path("nextChunkIndex")),
                point.path("score").asDouble()
        );
    }

    /**
     * 构造写入 Qdrant 的知识片段 payload，携带版本状态用于检索过滤和历史版本保留。
     *
     * @param document 知识文档
     * @param version  知识文档版本
     * @param chunk    知识片段
     * @return Qdrant payload
     */
    private Map<String, Object> buildPayload(KnowledgeDocument document, KnowledgeDocumentVersion version, KnowledgeChunk chunk) {
        Map<String, Object> payload = new LinkedHashMap<>();
        putLong(payload, "documentId", document.getId());
        putLong(payload, "documentVersionId", version.getId());
        putInteger(payload, "versionNo", version.getVersionNo());
        putText(payload, "documentTitle", document.getTitle());
        putText(payload, "fileName", version.getFileName());
        putText(payload, "documentStatus", document.getStatus());
        putText(payload, "versionStatus", version.getStatus());
        payload.put("isActiveVersion", Objects.equals(document.getActiveVersionId(), version.getId()));
        putLong(payload, "chunkId", chunk.getId());
        putInteger(payload, "chunkIndex", chunk.getChunkIndex());
        putText(payload, "chunkType", chunk.getChunkType());
        putText(payload, "sectionTitle", chunk.getSectionTitle());
        putText(payload, "headingPath", chunk.getHeadingPath());
        putText(payload, "sourceBlockType", chunk.getSourceBlockType());
        putText(payload, "sourceMetadataJson", chunk.getSourceMetadataJson());
        putText(payload, "content", chunk.getContent());
        putInteger(payload, "charCount", chunk.getCharCount());
        putInteger(payload, "startOffset", chunk.getStartOffset());
        putInteger(payload, "endOffset", chunk.getEndOffset());
        putInteger(payload, "prevChunkIndex", chunk.getPrevChunkIndex());
        putInteger(payload, "nextChunkIndex", chunk.getNextChunkIndex());
        return payload;
    }

    /**
     * 构造只检索当前激活且索引完成版本的 Qdrant filter。
     *
     * @return Qdrant filter payload
     */
    private Map<String, Object> activeVersionFilter() {
        return Map.of(
                "must", List.of(
                        matchCondition("isActiveVersion", true),
                        matchCondition("documentStatus", "ACTIVE"),
                        matchCondition("versionStatus", "INDEXED")
                )
        );
    }

    private Map<String, Object> matchCondition(String key, Object value) {
        return Map.of(
                "key", key,
                "match", Map.of("value", value)
        );
    }

    private void updatePayloadByDocumentId(Long documentId, Map<String, Object> payload) {
        updatePayload(payload, Map.of("must", List.of(matchCondition("documentId", documentId))));
    }

    private void updatePayloadByDocumentVersionId(Long documentVersionId, Map<String, Object> payload) {
        updatePayload(payload, Map.of("must", List.of(matchCondition("documentVersionId", documentVersionId))));
    }

    private void updatePayload(Map<String, Object> payload, Map<String, Object> filter) {
        qdrantRestClient.post()
                .uri("/collections/{collection}/points/payload?wait=true", collectionName)
                .body(Map.of(
                        "payload", payload,
                        "filter", filter
                ))
                .retrieve()
                .toBodilessEntity();
    }


    /**
     * 按过滤条件从 Qdrant 删除 point。
     *
     * @param filter Qdrant filter
     */
    private void deletePoints(Map<String, Object> filter) {
        qdrantRestClient.post()
                .uri("/collections/{collection}/points/delete?wait=true", collectionName)
                .body(Map.of("filter", filter))
                .retrieve()
                .toBodilessEntity();
    }
    /**
     * 向 payload 写入非空字符串字段。
     *
     * @param payload Qdrant payload
     * @param key     字段名
     * @param text    字段值
     */
    private void putText(Map<String, Object> payload, String key, String text) {
        if (text != null && !text.isBlank()) {
            payload.put(key, text);
        }
    }

    /**
     * 向 payload 写入非空 Long 字段。
     *
     * @param payload Qdrant payload
     * @param key     字段名
     * @param number  字段值
     */
    private void putLong(Map<String, Object> payload, String key, Long number) {
        if (number != null) {
            payload.put(key, number);
        }
    }

    /**
     * 向 payload 写入非空 Integer 字段。
     *
     * @param payload Qdrant payload
     * @param key     字段名
     * @param number  字段值
     */
    private void putInteger(Map<String, Object> payload, String key, Integer number) {
        if (number != null) {
            payload.put(key, number);
        }
    }

    private Long toLong(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isIntegralNumber()) {
            return value.asLong();
        }
        if (value.isFloatingPointNumber()) {
            return (long) value.asDouble();
        }
        if (value.isTextual() && !value.asText().isBlank()) {
            return Long.valueOf(value.asText());
        }
        return null;
    }

    private Integer toInteger(JsonNode value) {
        Long longValue = toLong(value);
        return longValue == null ? null : longValue.intValue();
    }

    private String toText(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        return value.asText();
    }

    private UUID buildVectorUuid(Long chunkId) {
        return UUID.nameUUIDFromBytes(("knowledge-chunk:" + chunkId).getBytes(StandardCharsets.UTF_8));
    }
}
