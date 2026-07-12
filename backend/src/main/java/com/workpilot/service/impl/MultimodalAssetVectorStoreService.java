package com.workpilot.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.config.MultimodalEmbeddingProperties;
import com.workpilot.pojo.entity.AgentRunAttachment;
import com.workpilot.pojo.vo.AgentImageSearchResultResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 多模态资源向量库服务：负责创建图片资源 collection 并写入图片/页面图/视频帧向量。
 */
@Service
@Slf4j
public class MultimodalAssetVectorStoreService {
    private final RestClient qdrantRestClient;
    private final ObjectMapper objectMapper;
    private final MultimodalEmbeddingProperties properties;
    private final AtomicBoolean collectionReady = new AtomicBoolean(false);
    private final Object collectionLock = new Object();

    public MultimodalAssetVectorStoreService(
            @Qualifier("qdrantRestClient") RestClient qdrantRestClient,
            ObjectMapper objectMapper,
            MultimodalEmbeddingProperties properties
    ) {
        this.qdrantRestClient = qdrantRestClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 写入单个附件图片资源的多模态向量和检索 payload。
     *
     * @param attachment    原始图片或派生图片附件
     * @param vector        图文对齐 image embedding
     * @param visionSummary 已生成的视觉摘要，可为空
     * @return Qdrant point id
     */
    public String upsertImageAsset(AgentRunAttachment attachment, List<Float> vector, String visionSummary) {
        validate(attachment, vector);
        UUID pointId = buildPointId(attachment.getId());
        try {
            ensureCollection();
            Map<String, Object> point = Map.of(
                    "id", pointId.toString(),
                    "vector", vector,
                    "payload", buildPayload(attachment, visionSummary)
            );
            qdrantRestClient.put()
                    .uri("/collections/{collection}/points?wait=true", properties.collection())
                    .body(Map.of("points", List.of(point)))
                    .retrieve()
                    .toBodilessEntity();
            log.info("多模态图片向量写入成功，attachmentId={}，pointId={}，collection={}", attachment.getId(), pointId, properties.collection());
            return pointId.toString();
        } catch (RuntimeException error) {
            throw new IllegalStateException("写入多模态图片向量失败", error);
        }
    }

    /**
     * 使用文本查询向量检索当前用户可见的图片资源，用于文搜图调试和后续多模态检索链路。
     *
     * @param queryVector    文本查询的多模态 embedding
     * @param ownerUsername 当前登录用户
     * @param conversationId 可选会话 ID；为空时检索当前用户全部图片资源
     * @param limit          返回数量
     * @return 图片资源检索结果列表
     */
    public List<AgentImageSearchResultResponse> searchImageAssets(
            List<Float> queryVector,
            String ownerUsername,
            String conversationId,
            int limit
    ) {
        validateSearch(queryVector, ownerUsername, limit);
        try {
            ensureCollection();
            JsonNode response = qdrantRestClient.post()
                    .uri("/collections/{collection}/points/query", properties.collection())
                    .body(Map.of(
                            "query", queryVector,
                            "filter", imageAssetFilter(ownerUsername, conversationId),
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
        } catch (RuntimeException error) {
            throw new IllegalStateException("检索多模态图片资源失败", error);
        }
    }

    /** 确保多模态资源 collection 存在。 */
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
                        .uri("/collections/{collection}", properties.collection())
                        .body(Map.of(
                                "vectors", Map.of(
                                        "size", properties.vectorSize(),
                                        "distance", "Cosine"
                                )
                        ))
                        .retrieve()
                        .toBodilessEntity();
            }
            collectionReady.set(true);
        }
    }

    /** 检查多模态资源 collection 是否存在。 */
    private boolean collectionExists() {
        try {
            qdrantRestClient.get()
                    .uri("/collections/{collection}", properties.collection())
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

    /** 校验附件资源和向量维度是否满足写入要求。 */
    private void validate(AgentRunAttachment attachment, List<Float> vector) {
        if (attachment == null || attachment.getId() == null) {
            throw new IllegalArgumentException("附件资源不能为空");
        }
        if (attachment.getObjectKey() == null || attachment.getObjectKey().isBlank()) {
            throw new IllegalArgumentException("附件 objectKey 不能为空");
        }
        if (vector == null || vector.isEmpty()) {
            throw new IllegalArgumentException("多模态向量不能为空");
        }
        if (vector.size() != properties.vectorSize()) {
            throw new IllegalArgumentException("多模态向量维度不正确，期望 %d，实际 %d".formatted(properties.vectorSize(), vector.size()));
        }
    }

    /** 校验多模态图片检索参数。 */
    private void validateSearch(List<Float> queryVector, String ownerUsername, int limit) {
        if (queryVector == null || queryVector.isEmpty()) {
            throw new IllegalArgumentException("查询向量不能为空");
        }
        if (queryVector.size() != properties.vectorSize()) {
            throw new IllegalArgumentException("查询向量维度不正确，期望 %d，实际 %d".formatted(properties.vectorSize(), queryVector.size()));
        }
        if (ownerUsername == null || ownerUsername.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("检索数量必须大于 0");
        }
    }

    /** 构造多模态图片向量 payload，用于后续过滤、引用和回溯原始附件。 */
    private Map<String, Object> buildPayload(AgentRunAttachment attachment, String visionSummary) {
        Map<String, Object> payload = new LinkedHashMap<>();
        putLong(payload, "attachmentId", attachment.getId());
        putLong(payload, "runId", attachment.getRunId());
        putText(payload, "conversationId", attachment.getConversationId());
        putText(payload, "ownerUsername", attachment.getOwnerUsername());
        putLong(payload, "parentAttachmentId", attachment.getParentAttachmentId());
        putText(payload, "sourceType", attachment.getSourceType());
        putText(payload, "source", attachment.getSource());
        putText(payload, "fileName", attachment.getFileName());
        putText(payload, "contentType", attachment.getContentType());
        putText(payload, "modality", attachment.getModality());
        putText(payload, "objectKey", attachment.getObjectKey());
        putInteger(payload, "sourceIndex", attachment.getSourceIndex());
        putDouble(payload, "timestampSeconds", attachment.getTimestampSeconds());
        putInteger(payload, "pageNumber", attachment.getPageNumber());
        putText(payload, "visionSummary", visionSummary);
        putText(payload, "assetKind", "image");
        return payload;
    }

    /** 构造图片资源检索 filter，限制为当前用户、图片资源和可选会话。 */
    private Map<String, Object> imageAssetFilter(String ownerUsername, String conversationId) {
        List<Map<String, Object>> must = new java.util.ArrayList<>();
        must.add(matchCondition("assetKind", "image"));
        must.add(matchCondition("ownerUsername", ownerUsername.strip()));
        if (conversationId != null && !conversationId.isBlank()) {
            must.add(matchCondition("conversationId", conversationId.strip()));
        }
        return Map.of("must", must);
    }

    /** 构造 Qdrant payload 精确匹配条件。 */
    private Map<String, Object> matchCondition(String key, Object value) {
        return Map.of(
                "key", key,
                "match", Map.of("value", value)
        );
    }

    /** 将 Qdrant point 转为图片资源检索响应。 */
    private AgentImageSearchResultResponse toSearchResult(JsonNode point) {
        JsonNode payload = point.path("payload");
        return new AgentImageSearchResultResponse(
                toLong(payload.path("attachmentId")),
                toLong(payload.path("runId")),
                toText(payload.path("conversationId")),
                toText(payload.path("fileName")),
                toText(payload.path("contentType")),
                toText(payload.path("objectKey")),
                toText(payload.path("source")),
                toText(payload.path("sourceType")),
                toInteger(payload.path("pageNumber")),
                toDouble(payload.path("timestampSeconds")),
                toText(payload.path("visionSummary")),
                toDouble(point.path("score"))
        );
    }

    /** 向 payload 写入非空字符串字段。 */
    private void putText(Map<String, Object> payload, String key, String value) {
        if (value != null && !value.isBlank()) {
            payload.put(key, value);
        }
    }

    /** 向 payload 写入非空 Long 字段。 */
    private void putLong(Map<String, Object> payload, String key, Long value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    /** 向 payload 写入非空 Integer 字段。 */
    private void putInteger(Map<String, Object> payload, String key, Integer value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    /** 向 payload 写入非空 Double 字段。 */
    private void putDouble(Map<String, Object> payload, String key, Double value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    /** 从 Qdrant payload 数字节点读取 Long，兼容字符串形式。 */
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

    /** 从 Qdrant payload 数字节点读取 Integer。 */
    private Integer toInteger(JsonNode value) {
        Long longValue = toLong(value);
        return longValue == null ? null : longValue.intValue();
    }

    /** 从 Qdrant payload 数字节点读取 Double。 */
    private Double toDouble(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asDouble();
        }
        if (value.isTextual() && !value.asText().isBlank()) {
            return Double.valueOf(value.asText());
        }
        return null;
    }

    /** 从 Qdrant payload 文本节点读取字符串。 */
    private String toText(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        return value.asText();
    }

    /** 基于附件 ID 生成稳定 Qdrant point UUID，保证重复写入可覆盖。 */
    private UUID buildPointId(Long attachmentId) {
        return UUID.nameUUIDFromBytes(("agent-attachment-image:" + attachmentId).getBytes(StandardCharsets.UTF_8));
    }
}
