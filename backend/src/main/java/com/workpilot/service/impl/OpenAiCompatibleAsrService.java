package com.workpilot.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.workpilot.config.AsrProperties;
import com.workpilot.service.AsrService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * OpenAI-compatible ASR 实现：通过 /audio/transcriptions 接口把音频附件转写为文本。
 */
@Slf4j
@Service
public class OpenAiCompatibleAsrService implements AsrService {
    private static final int MAX_LOG_TEXT_CHARS = 800;

    private final AsrProperties properties;

    public OpenAiCompatibleAsrService(AsrProperties properties) {
        this.properties = properties;
    }

    /**
     * 调用 OpenAI-compatible transcription API 转写音频；未启用、格式不适合或执行异常时均返回非阻塞状态。
     */
    @Override
    public AsrResult transcribe(String fileName, String contentType, byte[] content) {
        if (!properties.enabled()) {
            log.info("ASR 跳过：enabled=false，fileName={}，contentType={}", fileName, contentType);
            return AsrResult.skipped();
        }
        if (!isSupportedAudio(fileName, contentType)) {
            log.info("ASR 跳过：音频格式暂不支持，fileName={}，contentType={}", fileName, contentType);
            return AsrResult.skipped();
        }
        if (content == null || content.length == 0) {
            log.info("ASR 跳过：音频内容为空，fileName={}，contentType={}", fileName, contentType);
            return AsrResult.skipped();
        }
        if (!isConfigured()) {
            log.warn("ASR 配置不完整，fileName={}，provider={}，baseUrlBlank={}，apiKeyBlank={}",
                    fileName,
                    properties.provider(),
                    properties.baseUrl().isBlank(),
                    properties.apiKey().isBlank()
            );
            return AsrResult.failed("ASR 配置不完整，仍将按音频附件处理");
        }

        long startNanos = System.nanoTime();
        try {
            log.info(
                    "ASR 开始执行，fileName={}，contentType={}，bytes={}，provider={}，model={}，timeoutSeconds={}",
                    fileName,
                    contentType,
                    content.length,
                    properties.provider(),
                    properties.model(),
                    properties.timeoutSeconds()
            );
            String transcript = normalizeTranscript(callTranscriptionApi(fileName, contentType, content));
            long elapsedMs = elapsedMillis(startNanos);
            if (transcript.isBlank()) {
                log.info("ASR 执行完成但未识别出文本，fileName={}，耗时Ms={}", fileName, elapsedMs);
                return AsrResult.empty();
            }

            String truncated = truncate(transcript);
            log.info(
                    "ASR 转写成功，fileName={}，原始字符数={}，返回字符数={}，耗时Ms={}，文本预览=\n{}",
                    fileName,
                    transcript.length(),
                    truncated.length(),
                    elapsedMs,
                    previewForLog(truncated)
            );
            return AsrResult.transcribed(truncated);
        } catch (RestClientResponseException error) {
            log.warn(
                    "ASR API 调用失败，fileName={}，status={}，body={}，耗时Ms={}",
                    fileName,
                    error.getStatusCode(),
                    previewForLog(error.getResponseBodyAsString()),
                    elapsedMillis(startNanos),
                    error
            );
            return AsrResult.failed("ASR 转写失败，仍将按音频附件处理");
        } catch (RuntimeException error) {
            log.warn("ASR 执行失败，fileName={}，耗时Ms={}，异常类型={}", fileName, elapsedMillis(startNanos), error.getClass().getSimpleName(), error);
            return AsrResult.failed("ASR 转写失败，仍将按音频附件处理");
        }
    }

    /** 判断当前音频格式是否适合第一版 ASR 转写。 */
    private boolean isSupportedAudio(String fileName, String contentType) {
        String normalizedType = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        String normalizedName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return normalizedType.equals("audio/mpeg")
                || normalizedType.equals("audio/mp3")
                || normalizedType.equals("audio/wav")
                || normalizedType.equals("audio/wave")
                || normalizedType.equals("audio/x-wav")
                || normalizedType.equals("audio/mp4")
                || normalizedType.equals("audio/m4a")
                || normalizedType.equals("audio/x-m4a")
                || normalizedName.endsWith(".mp3")
                || normalizedName.endsWith(".wav")
                || normalizedName.endsWith(".m4a");
    }

    /** 判断 ASR API 调用所需配置是否完整。 */
    private boolean isConfigured() {
        return !properties.baseUrl().isBlank() && !properties.apiKey().isBlank();
    }

    /** 调用 OpenAI-compatible transcription API 并返回原始 transcript。 */
    private String callTranscriptionApi(String fileName, String contentType, byte[] content) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("model", properties.model());
        body.add("file", new NamedByteArrayResource(content, normalizeFileName(fileName)));

        JsonNode response = RestClient.builder()
                .baseUrl(trimTrailingSlash(properties.baseUrl()))
                .requestFactory(requestFactory())
                .build()
                .post()
                .uri("/audio/transcriptions")
                .headers(headers -> {
                    headers.setBearerAuth(properties.apiKey());
                    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
                })
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        return response == null ? "" : response.path("text").asText("");
    }

    /** 构造带超时时间的请求工厂，避免 ASR 长时间卡住附件上传。 */
    private org.springframework.http.client.SimpleClientHttpRequestFactory requestFactory() {
        org.springframework.http.client.SimpleClientHttpRequestFactory factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(properties.timeoutSeconds());
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        return factory;
    }

    /** 标准化转写文本，减少多余空行对提示词的污染。 */
    private String normalizeTranscript(String transcript) {
        if (transcript == null) {
            return "";
        }
        return transcript.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    /** 按配置限制 ASR 文本长度，避免长音频转写挤占本轮上下文。 */
    private String truncate(String text) {
        if (text.length() <= properties.maxChars()) {
            return text;
        }
        return text.substring(0, properties.maxChars());
    }

    /** 构建日志文本预览，避免 ASR 结果或错误响应过长刷屏。 */
    private String previewForLog(String text) {
        if (text == null || text.length() <= MAX_LOG_TEXT_CHARS) {
            return text == null ? "" : text;
        }
        return text.substring(0, MAX_LOG_TEXT_CHARS) + "...";
    }

    /** 计算从开始时间到当前的耗时毫秒。 */
    private long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** 去掉 baseUrl 末尾斜杠，保证后续 uri 拼接稳定。 */
    private String trimTrailingSlash(String baseUrl) {
        String normalized = baseUrl.strip();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /** 标准化文件名，避免 multipart 文件名为空。 */
    private String normalizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "audio.wav";
        }
        return fileName;
    }

    /** 带文件名的字节资源，供 RestClient 作为 multipart file 字段上传。 */
    private static class NamedByteArrayResource extends ByteArrayResource {
        private final String fileName;

        private NamedByteArrayResource(byte[] byteArray, String fileName) {
            super(byteArray);
            this.fileName = fileName;
        }

        @Override
        public String getFilename() {
            return fileName;
        }
    }
}