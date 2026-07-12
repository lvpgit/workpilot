package com.workpilot.service.impl;

import com.workpilot.config.VisionSummaryProperties;
import com.workpilot.service.VisionSummaryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ai-service 视觉摘要适配器：把图片 bytes 转为 data URL 后调用 ai-service 的 Vision LLM 摘要接口。
 */
@Service
@Slf4j
public class AiServiceVisionSummaryService implements VisionSummaryService {
    private final RestClient restClient;
    private final VisionSummaryProperties properties;

    public AiServiceVisionSummaryService(
            @Qualifier("aiServiceRestClient") RestClient restClient,
            VisionSummaryProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    @Override
    public VisionSummaryResult summarize(
            String fileName,
            String contentType,
            byte[] content,
            String source,
            int index,
            Double timestampSeconds
    ) {
        if (!properties.enabled()) {
            log.info("Vision summary 跳过：enabled=false，fileName={}，source={}", fileName, source);
            return VisionSummaryResult.skipped();
        }
        if (content == null || content.length == 0) {
            log.info("Vision summary 跳过：图片内容为空，fileName={}，source={}", fileName, source);
            return VisionSummaryResult.skipped();
        }
        String normalizedContentType = normalizeContentType(contentType);
        if (!normalizedContentType.startsWith("image/")) {
            log.info("Vision summary 跳过：非图片内容，fileName={}，contentType={}", fileName, contentType);
            return VisionSummaryResult.skipped();
        }

        try {
            log.info(
                    "Vision summary 开始生成，fileName={}，source={}，index={}，timestampSeconds={}，bytes={}",
                    fileName,
                    source,
                    index,
                    timestampSeconds,
                    content.length
            );
            VisionSummaryResponse response = restClient.post()
                    .uri("/attachments/vision-summary")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(buildRequestBody(fileName, normalizedContentType, content, source, index, timestampSeconds))
                    .retrieve()
                    .body(VisionSummaryResponse.class);
            String summary = response == null || response.summary() == null ? "" : response.summary().strip();
            if (summary.isBlank()) {
                log.info("Vision summary 结果为空，fileName={}，source={}", fileName, source);
                return VisionSummaryResult.empty();
            }
            log.info(
                    "Vision summary 生成成功，fileName={}，source={}，chars={}，预览=\n{}",
                    fileName,
                    source,
                    summary.length(),
                    previewForLog(summary)
            );
            return VisionSummaryResult.ready(summary);
        } catch (RestClientResponseException error) {
            log.warn(
                    "Vision summary 调用失败，fileName={}，source={}，status={}，body={}",
                    fileName,
                    source,
                    error.getStatusCode(),
                    previewForLog(error.getResponseBodyAsString())
            );
            return VisionSummaryResult.failed("Vision summary 调用失败，仍将按图片附件处理");
        } catch (RuntimeException error) {
            log.warn(
                    "Vision summary 生成失败，fileName={}，source={}，异常类型={}",
                    fileName,
                    source,
                    error.getClass().getSimpleName(),
                    error
            );
            return VisionSummaryResult.failed("Vision summary 生成失败，仍将按图片附件处理");
        }
    }

    /** 构建 ai-service 视觉摘要请求体，使用 data URL 传输图片内容。 */
    private Map<String, Object> buildRequestBody(
            String fileName,
            String contentType,
            byte[] content,
            String source,
            int index,
            Double timestampSeconds
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("file_name", fileName == null ? "" : fileName);
        body.put("content_type", contentType);
        body.put("data_url", buildDataUrl(content, contentType));
        body.put("source", source == null ? "" : source);
        body.put("index", Math.max(index, 0));
        body.put("timestamp_seconds", timestampSeconds);
        body.put("max_chars", properties.maxChars());
        return body;
    }

    /** 将图片 bytes 转为 OpenAI-compatible image_url 可用的 data URL。 */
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

    /** 构建日志预览，避免超长摘要或错误响应刷屏。 */
    private String previewForLog(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String normalized = text.strip();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500) + "...";
    }

    /** ai-service 视觉摘要响应。 */
    private record VisionSummaryResponse(String summary) {
    }
}
