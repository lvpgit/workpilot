package com.workpilot.service.impl;

import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.service.VectorStoreService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class VectorStoreServiceImpl implements VectorStoreService {
    private final RestClient restClient;
    private final String collectionName;
    private final int vectorSize;
    // 是否已经创建过集合，使用 AtomicBoolean 以支持高并发场景下的安全检查和状态更新
    private final AtomicBoolean collectionReady = new AtomicBoolean(false);
    private final Object collectionLock = new Object();

    public VectorStoreServiceImpl(
            @Value("${workpilot.qdrant.base-url}") String baseUrl,
            @Value("${workpilot.qdrant.collection}") String collectionName,
            @Value("${workpilot.qdrant.vector-size}") int vectorSize
    ) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
        this.collectionName = collectionName;
        this.vectorSize = vectorSize;
    }

    @Override
    public String upsertKnowledgeChunk(KnowledgeChunk chunk, List<Float> embedding) {
        validate(chunk, embedding);
        String vectorId = buildVectorId(chunk.getId());

        // 构造 Qdrant payload，包含必要的元信息以支持后续检索和调试
        Map<String, Object> payload = Map.of(
                "documentId", chunk.getDocumentId(),
                "chunkId", chunk.getId(),
                "chunkIndex", chunk.getChunkIndex(),
                "content", chunk.getContent(),
                "charCount", chunk.getCharCount()
        );

        try {
            ensureCollection();
            restClient.put()
                    .uri("/collections/{collectionName}/points?wait=true", collectionName)
                    .body(new UpsertPointsRequest(List.of(new QdrantPoint(vectorId, embedding, payload))))
                    .retrieve()
                    .toBodilessEntity();
            return vectorId;
        } catch (RuntimeException e) {
            throw new IllegalStateException("写入 Qdrant 失败", e);
        }
    }

    /**
     * 创建 Qdrant 集合，如果已存在则跳过。使用双重检查锁定确保线程安全且性能最优。
     *
     */
    private void ensureCollection() {
        if (collectionReady.get()) {
            return;
        }
        synchronized (collectionLock) {
            if (collectionReady.get()) {
                return;
            }
            if (!collectionExists()) {
                createCollection();
            }
            collectionReady.set(true);
        }
    }

    /**
     * 检查 Qdrant collection 是否存在
     *
     * @return
     */
    private boolean collectionExists() {
        try {
            restClient.get()
                    .uri("/collections/{collectionName}", collectionName)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return false;
            }
            throw new IllegalStateException("检查 Qdrant collection 失败", e);
        }
    }

    /**
     * 创建 Qdrant collection
     */
    private void createCollection() {
        try {
            restClient.put()
                    .uri("/collections/{collectionName}", collectionName)
                    .body(new CreateCollectionRequest(new VectorConfig(vectorSize, "Cosine")))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            throw new IllegalStateException("创建 Qdrant collection 失败", e);
        }
    }

    private void validate(KnowledgeChunk chunk, List<Float> embedding) {
        if (chunk == null) {
            throw new IllegalArgumentException("知识片段不能为空");
        }
        if (chunk.getId() == null) {
            throw new IllegalArgumentException("知识片段 ID 不能为空");
        }
        if (chunk.getDocumentId() == null) {
            throw new IllegalArgumentException("知识文档 ID 不能为空");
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
            throw new IllegalArgumentException("向量不能为空");
        }
        if (embedding.size() != vectorSize) {
            throw new IllegalArgumentException("向量维度不正确，期望 %d，实际 %d".formatted(vectorSize, embedding.size()));
        }
    }

    /**
     * 构建向量 ID
     *
     * @param chunkId
     * @return
     */
    private String buildVectorId(Long chunkId) {
        return UUID.nameUUIDFromBytes(("knowledge-chunk:" + chunkId).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private record CreateCollectionRequest(VectorConfig vectors) {
    }

    private record VectorConfig(int size, String distance) {
    }

    private record UpsertPointsRequest(List<QdrantPoint> points) {
    }

    private record QdrantPoint(String id, List<Float> vector, Map<String, Object> payload) {
    }
}
