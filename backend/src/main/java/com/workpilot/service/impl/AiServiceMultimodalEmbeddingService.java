package com.workpilot.service.impl;

import com.workpilot.config.MultimodalEmbeddingProperties;
import com.workpilot.service.MultimodalEmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ai-service 多模态 embedding 适配器：负责调用 ai-service 生成图片或文本的图文对齐向量。
 */
@Service
@Slf4j
public class AiServiceMultimodalEmbeddingService implements MultimodalEmbeddingService {
    private final RestClient restClient;
    private final MultimodalEmbeddingProperties properties;

    public AiServiceMultimodalEmbeddingService(
            @Qualifier("aiServiceRestClient") RestClient restClient,
            MultimodalEmbeddingProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    @Override
    public MultimodalEmbeddingResult embedImage(String fileName, String contentType, byte[] content) {
        if (!properties.enabled()) {
            log.info("Image embedding 跳过：enabled=false，fileName={}", fileName);
            return MultimodalEmbeddingResult.skipped();
        }
        if (content == null || content.length == 0) {
            log.info("Image embedding 跳过：图片内容为空，fileName={}", fileName);
            return MultimodalEmbeddingResult.skipped();
        }
        String normalizedContentType = normalizeContentType(contentType);
        if (!normalizedContentType.startsWith("image/")) {
            log.info("Image embedding 跳过：非图片内容，fileName={}，contentType={}", fileName, contentType);
            return MultimodalEmbeddingResult.skipped();
        }

        try {
            log.info("Image embedding 开始生成，fileName={}，bytes={}，contentType={}", fileName, content.length, normalizedContentType);
            MultimodalEmbeddingResponse response = restClient.post()
                    .uri("/embeddings/multimodal/image")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(buildRequestBody(fileName, normalizedContentType, content))
                    .retrieve()
                    .body(MultimodalEmbeddingResponse.class);
            List<Float> vector = response == null || response.vector() == null ? List.of() : response.vector();
            if (vector.isEmpty()) {
                log.warn("Image embedding 返回空向量，fileName={}", fileName);
                return MultimodalEmbeddingResult.failed("Image embedding 返回空向量");
            }
            log.info("Image embedding 生成成功，fileName={}，dimension={}", fileName, vector.size());
            return MultimodalEmbeddingResult.ready(vector);
        } catch (RestClientResponseException error) {
            log.warn(
                    "Image embedding 调用失败，fileName={}，status={}，body={}",
                    fileName,
                    error.getStatusCode(),
                    previewForLog(error.getResponseBodyAsString())
            );
            return MultimodalEmbeddingResult.failed("Image embedding 调用失败");
        } catch (RuntimeException error) {
            log.warn(
                    "Image embedding 生成失败，fileName={}，异常类型={}，message={}",
                    fileName,
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
            return MultimodalEmbeddingResult.failed("Image embedding 生成失败");
        }
    }

    @Override
    public MultimodalEmbeddingResult embedText(String text) {
        if (!properties.enabled()) {
            log.info("Text embedding 跳过：enabled=false");
            return MultimodalEmbeddingResult.skipped();
        }
        if (text == null || text.isBlank()) {
            log.info("Text embedding 跳过：查询文本为空");
            return MultimodalEmbeddingResult.skipped();
        }

        try {
            String normalizedText = text.strip();
            log.info("Text embedding 开始生成，chars={}", normalizedText.length());
            MultimodalEmbeddingResponse response = restClient.post()
                    .uri("/embeddings/multimodal/text")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("text", normalizedText))
                    .retrieve()
                    .body(MultimodalEmbeddingResponse.class);
            List<Float> vector = response == null || response.vector() == null ? List.of() : response.vector();
            if (vector.isEmpty()) {
                log.warn("Text embedding 返回空向量，query={}", previewForLog(normalizedText));
                return MultimodalEmbeddingResult.failed("Text embedding 返回空向量");
            }
            log.info("Text embedding 生成成功，dimension={}", vector.size());
            return MultimodalEmbeddingResult.ready(vector);
        } catch (RestClientResponseException error) {
            log.warn(
                    "Text embedding 调用失败，status={}，body={}",
                    error.getStatusCode(),
                    previewForLog(error.getResponseBodyAsString())
            );
            return MultimodalEmbeddingResult.failed("Text embedding 调用失败");
        } catch (RuntimeException error) {
            log.warn(
                    "Text embedding 生成失败，异常类型={}，message={}",
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
            return MultimodalEmbeddingResult.failed("Text embedding 生成失败");
        }
    }

    /** 构建 ai-service 多模态图片 embedding 请求体。 */
    private Map<String, Object> buildRequestBody(String fileName, String contentType, byte[] content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("file_name", fileName == null ? "" : fileName);
        body.put("content_type", contentType);
        body.put("data_url", buildDataUrl(content, contentType));
        return body;
    }

    /** 将图片 bytes 转为 data URL，供 ai-service 解码为 PIL Image。 */
    private String buildDataUrl(byte[] content, String contentType) {
        return "data:%s;base64,%s".formatted(
                contentType,
                Base64.getEncoder().encodeToString(content)
        );
    }

    /** 归一化图片 MIME 类型；缺失时默认按 PNG 处理。 */
    private String normalizeContentType(String contentType) {
        String normalized = contentType == null ? "" : contentType.strip().toLowerCase();
        return normalized.isBlank() ? "image/png" : normalized;
    }

    /** 构建日志预览，避免超长错误响应刷屏。 */
    private String previewForLog(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String normalized = text.strip();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500) + "...";
    }

    /** ai-service 多模态 embedding 响应。 */
    private record MultimodalEmbeddingResponse(List<Float> vector, String model, int dimension) {
    }
}
