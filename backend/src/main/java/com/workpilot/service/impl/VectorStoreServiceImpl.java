package com.workpilot.service.impl;

import com.workpilot.config.QdrantProperties;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.VectorStoreService;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.ScoredPoint;
import io.qdrant.client.grpc.Points.SearchPoints;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.qdrant.client.PointIdFactory.id;
import static io.qdrant.client.ValueFactory.value;
import static io.qdrant.client.VectorsFactory.vectors;
import static io.qdrant.client.WithPayloadSelectorFactory.enable;

@Service
public class VectorStoreServiceImpl implements VectorStoreService {
    private final QdrantClient client;
    private final String collectionName;
    private final int vectorSize;
    private final AtomicBoolean collectionReady = new AtomicBoolean(false);
    private final Object collectionLock = new Object();

    public VectorStoreServiceImpl(QdrantClient client, QdrantProperties properties) {
        this.client = client;
        this.collectionName = properties.collection();
        this.vectorSize = properties.vectorSize();
    }

    @Override
    public List<KnowledgeSearchResult> searchKnowledgeChunks(List<Float> embedding, int limit) {
        validateEmbedding(embedding);
        if (limit <= 0) {
            throw new IllegalArgumentException("检索数量必须大于 0");
        }

        try {
            ensureCollection();
            List<ScoredPoint> points = client.searchAsync(SearchPoints.newBuilder()
                    .setCollectionName(collectionName)
                    .addAllVector(embedding)
                    .setWithPayload(enable(true))
                    .setLimit(limit)
                    .build()).get();
            return points.stream()
                    .map(this::toSearchResult)
                    .toList();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("检索 Qdrant 被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("检索 Qdrant 失败", e);
        }
    }

    @Override
    public String upsertKnowledgeChunk(KnowledgeDocument document, KnowledgeChunk chunk, List<Float> embedding) {
        validate(document, chunk, embedding);
        UUID vectorUuid = buildVectorUuid(chunk.getId());

        try {
            ensureCollection();
            // 创建向量
            PointStruct point = PointStruct.newBuilder()
                    .setId(id(vectorUuid))
                    .setVectors(vectors(embedding))
                    .putAllPayload(Map.of(
                            "documentId", value(chunk.getDocumentId()),
                            "documentTitle", value(document.getTitle()),
                            "fileName", value(document.getFileName() == null ? "" : document.getFileName()),
                            "chunkId", value(chunk.getId()),
                            "chunkIndex", value(chunk.getChunkIndex()),
                            "content", value(chunk.getContent()),
                            "charCount", value(chunk.getCharCount())
                    ))
                    .build();
            client.upsertAsync(collectionName, List.of(point)).get();
            return vectorUuid.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("写入 Qdrant 被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("写入 Qdrant 失败", e);
        }
    }

    private void ensureCollection() throws ExecutionException, InterruptedException {
        if (collectionReady.get()) {
            return;
        }
        synchronized (collectionLock) {
            if (collectionReady.get()) {
                return;
            }
            if (!client.collectionExistsAsync(collectionName).get()) {
                client.createCollectionAsync(collectionName, VectorParams.newBuilder()
                        .setDistance(Distance.Cosine)
                        .setSize(vectorSize)
                        .build()).get();
            }
            collectionReady.set(true);
        }
    }

    private void validate(KnowledgeDocument document, KnowledgeChunk chunk, List<Float> embedding) {
        if (document == null) {
            throw new IllegalArgumentException("知识文档不能为空");
        }
        if (document.getTitle() == null || document.getTitle().isBlank()) {
            throw new IllegalArgumentException("知识文档标题不能为空");
        }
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
        validateEmbedding(embedding);
    }

    private void validateEmbedding(List<Float> embedding) {
        if (embedding == null) {
            throw new IllegalArgumentException("向量不能为空");
        }
        if (embedding.size() != vectorSize) {
            throw new IllegalArgumentException("向量维度不正确，期望 %d，实际 %d".formatted(vectorSize, embedding.size()));
        }
    }

    private KnowledgeSearchResult toSearchResult(ScoredPoint point) {
        Map<String, io.qdrant.client.grpc.JsonWithInt.Value> payload = point.getPayloadMap();
        return new KnowledgeSearchResult(
                toLong(payload.get("documentId")),
                null,
                null,
                toLong(payload.get("chunkId")),
                toInteger(payload.get("chunkIndex")),
                toText(payload.get("content")),
                toInteger(payload.get("charCount")),
                (double) point.getScore()
        );
    }

    private Long toLong(io.qdrant.client.grpc.JsonWithInt.Value value) {
        if (value == null) {
            return null;
        }
        return switch (value.getKindCase()) {
            case INTEGER_VALUE -> value.getIntegerValue();
            case DOUBLE_VALUE -> (long) value.getDoubleValue();
            case STRING_VALUE -> value.getStringValue().isBlank() ? null : Long.valueOf(value.getStringValue());
            default -> null;
        };
    }

    private Integer toInteger(io.qdrant.client.grpc.JsonWithInt.Value value) {
        Long longValue = toLong(value);
        return longValue == null ? null : longValue.intValue();
    }

    private String toText(io.qdrant.client.grpc.JsonWithInt.Value value) {
        if (value == null) {
            return null;
        }
        return switch (value.getKindCase()) {
            case STRING_VALUE -> value.getStringValue();
            case INTEGER_VALUE -> String.valueOf(value.getIntegerValue());
            case DOUBLE_VALUE -> String.valueOf(value.getDoubleValue());
            case BOOL_VALUE -> String.valueOf(value.getBoolValue());
            default -> null;
        };
    }

    private UUID buildVectorUuid(Long chunkId) {
        return UUID.nameUUIDFromBytes(("knowledge-chunk:" + chunkId).getBytes(StandardCharsets.UTF_8));
    }

}
