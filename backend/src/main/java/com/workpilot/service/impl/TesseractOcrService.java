package com.workpilot.service.impl;

import com.workpilot.config.OcrProperties;
import com.workpilot.service.OcrService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Tesseract OCR 实现：通过本机 tesseract 命令识别图片文字，适合作为第一版可替换适配器。
 */
@Slf4j
@Service
public class TesseractOcrService implements OcrService {
    private static final int MAX_LOG_TEXT_CHARS = 800;
    private static final int TSV_MIN_COLUMNS = 12;
    private static final int TSV_PAGE_NUM_INDEX = 1;
    private static final int TSV_BLOCK_NUM_INDEX = 2;
    private static final int TSV_PAR_NUM_INDEX = 3;
    private static final int TSV_LINE_NUM_INDEX = 4;
    private static final int TSV_CONFIDENCE_INDEX = 10;
    private static final int TSV_TEXT_INDEX = 11;

    private final OcrProperties properties;

    public TesseractOcrService(OcrProperties properties) {
        this.properties = properties;
    }

    /**
     * 调用 tesseract 命令识别图片文字；未启用、格式不适合或执行异常时均返回非阻塞状态。
     */
    @Override
    public OcrResult extractText(String fileName, String contentType, byte[] content) {
        if (!properties.enabled()) {
            log.info("OCR 跳过：enabled=false，fileName={}，contentType={}", fileName, contentType);
            return OcrResult.skipped();
        }
        if (!isSupportedImage(fileName, contentType)) {
            log.info("OCR 跳过：图片格式暂不支持，fileName={}，contentType={}", fileName, contentType);
            return OcrResult.skipped();
        }
        if (content == null || content.length == 0) {
            log.info("OCR 跳过：图片内容为空，fileName={}，contentType={}", fileName, contentType);
            return OcrResult.skipped();
        }

        long startNanos = System.nanoTime();
        Path tempFile = null;
        try {
            log.info(
                    "OCR 开始执行，fileName={}，contentType={}，bytes={}，command={}，language={}，timeoutSeconds={}，pageSegMode={}，minConfidence={}",
                    fileName,
                    contentType,
                    content.length,
                    properties.command(),
                    properties.language(),
                    properties.timeoutSeconds(),
                    properties.pageSegMode(),
                    properties.minConfidence()
            );
            tempFile = Files.createTempFile("workpilot-ocr-", extensionFor(fileName, contentType));
            Files.write(tempFile, content);
            String output = runTesseract(tempFile);
            String normalized = normalizeOutput(output);
            long elapsedMs = elapsedMillis(startNanos);
            if (normalized.isBlank()) {
                log.info("OCR 执行完成但未识别出高置信度文本，fileName={}，耗时Ms={}", fileName, elapsedMs);
                return OcrResult.empty();
            }

            String truncated = truncate(normalized);
            log.info(
                    "OCR 识别成功，fileName={}，原始字符数={}，返回字符数={}，耗时Ms={}，文本预览=\n{}",
                    fileName,
                    normalized.length(),
                    truncated.length(),
                    elapsedMs,
                    previewForLog(truncated)
            );
            return OcrResult.ready(truncated);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            log.warn("OCR 执行被中断，fileName={}，耗时Ms={}", fileName, elapsedMillis(startNanos), error);
            return OcrResult.failed("OCR 执行被中断，仍将按图片附件处理");
        } catch (Exception error) {
            log.warn("OCR 执行失败，fileName={}，耗时Ms={}，异常类型={}", fileName, elapsedMillis(startNanos), error.getClass().getSimpleName(), error);
            return OcrResult.failed("OCR 识别失败，仍将按图片附件处理");
        } finally {
            deleteTempFile(tempFile);
        }
    }

    /** 判断当前图片格式是否适合直接交给 tesseract。 */
    private boolean isSupportedImage(String fileName, String contentType) {
        String normalizedType = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        String normalizedName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return normalizedType.equals("image/png")
                || normalizedType.equals("image/jpeg")
                || normalizedType.equals("image/jpg")
                || normalizedName.endsWith(".png")
                || normalizedName.endsWith(".jpg")
                || normalizedName.endsWith(".jpeg");
    }

    /** 调用 tesseract 命令并返回高置信度文本，stderr 只作为诊断日志。 */
    private String runTesseract(Path imageFile) throws IOException, InterruptedException {
        Path outputFile = Files.createTempFile("workpilot-ocr-output-", ".tsv");
        Path errorFile = Files.createTempFile("workpilot-ocr-error-", ".txt");
        try {
            Process process = new ProcessBuilder(
                    properties.command(),
                    imageFile.toAbsolutePath().toString(),
                    "stdout",
                    "-l",
                    properties.language(),
                    "--psm",
                    String.valueOf(properties.pageSegMode()),
                    "tsv"
            ).redirectOutput(outputFile.toFile()).redirectError(errorFile.toFile()).start();

            boolean finished = process.waitFor(properties.timeoutSeconds(), TimeUnit.SECONDS);
            String tsvOutput = Files.readString(outputFile, StandardCharsets.UTF_8);
            String errorOutput = Files.readString(errorFile, StandardCharsets.UTF_8);
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("OCR 执行超时");
            }
            if (!errorOutput.isBlank()) {
                log.info("OCR 命令诊断输出：\n{}", previewForLog(errorOutput.strip()));
            }
            if (process.exitValue() != 0) {
                throw new IOException("OCR 命令执行失败：" + errorOutput.strip());
            }
            return parseHighConfidenceText(tsvOutput);
        } finally {
            deleteTempFile(outputFile);
            deleteTempFile(errorFile);
        }
    }

    /** 从 tesseract TSV 结果中抽取超过置信度阈值的词，并按原始行号合并。 */
    private String parseHighConfidenceText(String tsvOutput) {
        if (tsvOutput == null || tsvOutput.isBlank()) {
            return "";
        }

        Map<String, List<String>> wordsByLine = new LinkedHashMap<>();
        int totalWords = 0;
        int acceptedWords = 0;
        for (String row : tsvOutput.split("\\R")) {
            String[] columns = row.split("\\t", -1);
            if (columns.length < TSV_MIN_COLUMNS || "conf".equalsIgnoreCase(columns[TSV_CONFIDENCE_INDEX])) {
                continue;
            }

            String word = columns[TSV_TEXT_INDEX].trim();
            if (word.isBlank()) {
                continue;
            }

            totalWords++;
            int confidence = parseConfidence(columns[TSV_CONFIDENCE_INDEX]);
            if (confidence < properties.minConfidence()) {
                continue;
            }

            acceptedWords++;
            String lineKey = "%s-%s-%s-%s".formatted(
                    columns[TSV_PAGE_NUM_INDEX],
                    columns[TSV_BLOCK_NUM_INDEX],
                    columns[TSV_PAR_NUM_INDEX],
                    columns[TSV_LINE_NUM_INDEX]
            );
            wordsByLine.computeIfAbsent(lineKey, ignored -> new ArrayList<>()).add(word);
        }

        if (totalWords > 0) {
            log.info("OCR 置信度过滤完成，总词数={}，保留词数={}，minConfidence={}", totalWords, acceptedWords, properties.minConfidence());
        }
        return joinLines(wordsByLine);
    }

    /** 解析 TSV 置信度；无法解析或布局级别的 -1 都视为低置信度。 */
    private int parseConfidence(String confidenceText) {
        try {
            return Math.round(Float.parseFloat(confidenceText));
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    /** 将通过置信度过滤的词按行合并为 OCR 文本。 */
    private String joinLines(Map<String, List<String>> wordsByLine) {
        List<String> lines = wordsByLine.values().stream()
                .map(words -> String.join(" ", words).trim())
                .filter(line -> !line.isBlank())
                .toList();
        return String.join("\n", lines);

    }

    /** 根据文件名或 MIME 类型选择临时文件后缀，便于 tesseract 判断图片格式。 */
    private String extensionFor(String fileName, String contentType) {
        String normalizedName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (normalizedName.endsWith(".jpg") || normalizedName.endsWith(".jpeg")) {
            return ".jpg";
        }
        if (normalizedName.endsWith(".png") || "image/png".equalsIgnoreCase(contentType)) {
            return ".png";
        }
        return ".jpg";
    }

    /** 标准化 OCR 输出，减少多余空行对提示词的污染。 */
    private String normalizeOutput(String output) {
        if (output == null) {
            return "";
        }
        return output.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    /** 按配置限制 OCR 文本长度，避免图片文字过多挤占本轮上下文。 */
    private String truncate(String text) {
        if (text.length() <= properties.maxChars()) {
            return text;
        }
        return text.substring(0, properties.maxChars());
    }

    /** 构建日志文本预览，避免 OCR 结果过长刷屏。 */
    private String previewForLog(String text) {
        if (text.length() <= MAX_LOG_TEXT_CHARS) {
            return text;
        }
        return text.substring(0, MAX_LOG_TEXT_CHARS) + "...";
    }

    /** 计算从开始时间到当前的耗时毫秒。 */
    private long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** 清理 OCR 临时文件，失败只记录日志不影响主流程。 */
    private void deleteTempFile(Path tempFile) {
        if (tempFile == null) {
            return;
        }
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException error) {
            log.warn("OCR 临时文件删除失败，path={}", tempFile, error);
        }
    }
}