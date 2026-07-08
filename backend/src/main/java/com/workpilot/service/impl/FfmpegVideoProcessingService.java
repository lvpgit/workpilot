package com.workpilot.service.impl;

import com.workpilot.config.VideoProcessingProperties;
import com.workpilot.service.AsrService;
import com.workpilot.service.VideoProcessingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * ffmpeg 视频处理实现：从视频中抽取音频轨道和关键帧，并复用 ASR 服务生成文本上下文。
 */
@Service
public class FfmpegVideoProcessingService implements VideoProcessingService {
    private static final Logger log = LoggerFactory.getLogger(FfmpegVideoProcessingService.class);
    private static final String EXTRACTED_AUDIO_CONTENT_TYPE = "audio/mpeg";
    private static final DateTimeFormatter DEBUG_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final VideoProcessingProperties properties;
    private final AsrService asrService;

    public FfmpegVideoProcessingService(VideoProcessingProperties properties, AsrService asrService) {
        this.properties = properties;
        this.asrService = asrService;
    }

    /**
     * 处理视频附件：保存临时视频，抽关键帧，抽音频，再把音频交给 ASR 转写。
     */
    @Override
    public VideoResult process(String fileName, String contentType, byte[] content) {
        String receivedContext = buildReceivedContextText(fileName, contentType, content.length);
        if (!properties.enabled()) {
            log.info("视频处理跳过：enabled=false，fileName={}，contentType={}", fileName, contentType);
            return VideoResult.received(receivedContext + System.lineSeparator() + "视频处理状态：未启用视频处理。");
        }
        if (content.length == 0) {
            return VideoResult.failed(receivedContext, "视频内容为空，无法处理");
        }

        Path videoFile = null;
        Path audioFile = null;
        Path frameDir = null;
        List<DerivedResource> frameResources = List.of();
        try {
            videoFile = Files.createTempFile("workpilot-video-", extensionFor(fileName, ".mp4"));
            audioFile = Files.createTempFile("workpilot-video-audio-", ".mp3");
            frameDir = Files.createTempDirectory("workpilot-video-frames-");
            Files.write(videoFile, content);

            log.info(
                    "视频处理开始，fileName={}，contentType={}，bytes={}，ffmpegCommand={}，timeoutSeconds={}，extractFrames={}，targetFrameIntervalSeconds={}，maxFrames={}",
                    fileName,
                    contentType,
                    content.length,
                    properties.ffmpegCommand(),
                    properties.timeoutSeconds(),
                    properties.extractFrames(),
                    properties.frameIntervalSeconds(),
                    properties.maxFrames()
            );
            frameResources = tryExtractFramesIfEnabled(videoFile, frameDir, fileName);
            String ffmpegOutput = extractAudio(videoFile, audioFile);
            if (!Files.exists(audioFile) || Files.size(audioFile) == 0) {
                log.info("视频未抽取到有效音频，fileName={}，ffmpegOutput={}", fileName, previewForLog(ffmpegOutput));
                return VideoResult.empty(
                        receivedContext + frameContextText(frameResources) + System.lineSeparator() + "视频处理状态：未抽取到有效音频轨道或音频为空。",
                        frameResources
                );
            }

            preserveExtractedAudioIfEnabled(audioFile, fileName);
            byte[] audioBytes = Files.readAllBytes(audioFile);
            log.info("视频音频抽取成功，fileName={}，audioBytes={}", fileName, audioBytes.length);
            AsrService.AsrResult asrResult = asrService.transcribe(fileName + ".audio.mp3", EXTRACTED_AUDIO_CONTENT_TYPE, audioBytes);
            log.info("视频 ASR 处理完成，fileName={}，status={}，textChars={}，errorMessage={}", fileName, asrResult.status(), asrResult.text().length(), previewForLog(asrResult.errorMessage()));
            VideoResult result = toVideoResult(receivedContext + frameContextText(frameResources), asrResult, frameResources);
            log.info("视频处理完成，fileName={}，status={}，textChars={}，derivedResources={}", fileName, result.status(), result.text().length(), result.derivedResources().size());
            return result;
        } catch (IOException error) {
            log.warn("视频处理失败，fileName={}，异常类型={}", fileName, error.getClass().getSimpleName(), error);
            return VideoResult.failed(
                    receivedContext + frameContextText(frameResources),
                    "视频处理失败，仍将按视频附件处理",
                    frameResources
            );
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            log.warn("视频处理被中断，fileName={}", fileName, error);
            return VideoResult.failed(
                    receivedContext + frameContextText(frameResources),
                    "视频处理被中断，仍将按视频附件处理",
                    frameResources
            );
        } finally {
            deleteTempFile(videoFile);
            deleteTempFile(audioFile);
            deleteTempDirectory(frameDir);
        }
    }

    /** 将 ASR 结果映射成视频附件状态，避免前端把视频和纯音频状态混淆。 */
    private VideoResult toVideoResult(String receivedContext, AsrService.AsrResult asrResult, List<DerivedResource> frameResources) {
        return switch (asrResult.status()) {
            case "audio_transcribed" -> VideoResult.transcribed(receivedContext + System.lineSeparator()
                    + "视频处理状态：已抽取音频并完成语音转写。" + System.lineSeparator()
                    + "视频音频转写：" + System.lineSeparator()
                    + asrResult.text(), frameResources);
            case "audio_transcript_empty" -> VideoResult.empty(receivedContext + System.lineSeparator()
                    + "视频处理状态：已抽取音频，但未识别到有效语音文本。", frameResources);
            case "audio_transcript_failed" -> VideoResult.failed(receivedContext + System.lineSeparator()
                    + "视频处理状态：已抽取音频，但 ASR 转写失败。", asrResult.errorMessage(), frameResources);
            default -> VideoResult.received(receivedContext + System.lineSeparator()
                    + "视频处理状态：音频抽取完成，但 ASR 未启用或未返回转写内容。", frameResources);
        };
    }

    /** 尝试抽取视频关键帧；抽帧失败不阻断后续音频抽取和 ASR。 */
    private List<DerivedResource> tryExtractFramesIfEnabled(Path videoFile, Path frameDir, String sourceFileName) throws InterruptedException {
        try {
            return extractFramesIfEnabled(videoFile, frameDir, sourceFileName);
        } catch (IOException error) {
            log.warn("视频抽帧失败，继续尝试音频 ASR，sourceFileName={}，异常类型={}，message={}", sourceFileName, error.getClass().getSimpleName(), previewForLog(error.getMessage()));
            return List.of();
        }
    }

    /** 按视频全时长均匀抽取关键帧，返回可上传到对象存储的派生图片资源。 */
    private List<DerivedResource> extractFramesIfEnabled(Path videoFile, Path frameDir, String sourceFileName) throws IOException, InterruptedException {
        if (!properties.extractFrames()) {
            return List.of();
        }

        double durationSeconds = probeDurationSeconds(videoFile);
        int targetFrameCount = calculateTargetFrameCount(durationSeconds);
        List<Double> timestamps = buildUniformFrameTimestamps(durationSeconds, targetFrameCount);
        log.info(
                "视频均匀抽帧开始，sourceFileName={}，durationSeconds={}，targetFrameIntervalSeconds={}，targetFrameCount={}，maxFrames={}，timestamps={}",
                sourceFileName,
                durationSeconds,
                properties.frameIntervalSeconds(),
                targetFrameCount,
                properties.maxFrames(),
                timestamps
        );

        List<Path> frames = new ArrayList<>();
        List<Double> extractedTimestamps = new ArrayList<>();
        for (int index = 0; index < timestamps.size(); index++) {
            double timestampSeconds = timestamps.get(index);
            Path framePath = frameDir.resolve("frame-" + String.format("%03d", index + 1) + ".jpg");
            try {
                extractFrameAtTimestamp(videoFile, framePath, timestampSeconds);
                if (Files.exists(framePath) && Files.size(framePath) > 0) {
                    frames.add(framePath);
                    extractedTimestamps.add(timestampSeconds);
                } else {
                    log.info("视频指定时间点未抽取到关键帧，sourceFileName={}，timestampSeconds={}", sourceFileName, timestampSeconds);
                }
            } catch (IOException error) {
                log.warn("视频单帧抽取失败，继续抽取后续帧，sourceFileName={}，timestampSeconds={}，异常类型={}，message={}", sourceFileName, timestampSeconds, error.getClass().getSimpleName(), previewForLog(error.getMessage()));
            }
        }

        if (frames.isEmpty()) {
            log.info("视频未抽取到关键帧，sourceFileName={}，durationSeconds={}，timestamps={}", sourceFileName, durationSeconds, timestamps);
            return List.of();
        }

        preserveExtractedFramesIfEnabled(frames, sourceFileName);
        log.info("视频均匀抽帧完成，sourceFileName={}，frameCount={}，maxFrames={}", sourceFileName, frames.size(), properties.maxFrames());

        List<DerivedResource> resources = new ArrayList<>();
        for (int index = 0; index < frames.size(); index++) {
            Path frame = frames.get(index);
            int frameIndex = index + 1;
            double timestampSeconds = extractedTimestamps.get(index);
            resources.add(new DerivedResource(
                    safeFileName(sourceFileName) + ".frame-" + String.format("%03d", frameIndex) + ".jpg",
                    "image/jpeg",
                    "image",
                    "video_frame",
                    frameIndex,
                    timestampSeconds,
                    Files.readAllBytes(frame)
            ));
        }
        log.info("视频关键帧资源构建完成，sourceFileName={}，resources={}", sourceFileName, frameSummaryForLog(resources));
        return resources;
    }

    /** 调用 ffmpeg 在指定时间点抽取单张关键帧。 */
    private void extractFrameAtTimestamp(Path videoFile, Path framePath, double timestampSeconds) throws IOException, InterruptedException {
        List<String> command = List.of(
                properties.ffmpegCommand(),
                "-y",
                "-ss",
                formatSeconds(timestampSeconds),
                "-i",
                videoFile.toString(),
                "-frames:v",
                "1",
                "-q:v",
                "2",
                framePath.toString()
        );
        runCommand(command, "ffmpeg 单帧抽取执行超时");
    }

    /** 使用 ffprobe 获取视频时长，供全时长均匀抽帧计算时间点。 */
    private double probeDurationSeconds(Path videoFile) throws IOException, InterruptedException {
        List<String> command = List.of(
                ffprobeCommand(),
                "-v",
                "error",
                "-show_entries",
                "format=duration",
                "-of",
                "default=nokey=1:noprint_wrappers=1",
                videoFile.toString()
        );
        String output = runCommand(command, "ffprobe 获取视频时长超时").strip();
        try {
            double durationSeconds = Double.parseDouble(output.lines().findFirst().orElse("0").strip());
            if (durationSeconds <= 0D || Double.isNaN(durationSeconds) || Double.isInfinite(durationSeconds)) {
                throw new IOException("ffprobe 返回的视频时长无效：" + previewForLog(output));
            }
            return durationSeconds;
        } catch (NumberFormatException error) {
            throw new IOException("ffprobe 返回的视频时长无法解析：" + previewForLog(output), error);
        }
    }

    /** 根据视频时长、目标间隔和最大帧数，计算本次实际抽帧数量。 */
    private int calculateTargetFrameCount(double durationSeconds) {
        int maxFrames = Math.max(1, properties.maxFrames());
        int targetIntervalSeconds = Math.max(1, properties.frameIntervalSeconds());
        int durationBasedFrames = (int) Math.ceil(durationSeconds / targetIntervalSeconds) + 1;
        return Math.max(1, Math.min(maxFrames, durationBasedFrames));
    }

    /** 构建覆盖视频起点到接近终点的均匀抽帧时间点。 */
    private List<Double> buildUniformFrameTimestamps(double durationSeconds, int frameCount) {
        int normalizedFrameCount = Math.max(1, frameCount);
        double safeEndSecond = Math.max(0D, durationSeconds - 0.2D);
        if (normalizedFrameCount == 1) {
            return List.of(roundSeconds(Math.min(safeEndSecond, durationSeconds / 2D)));
        }
        List<Double> timestamps = new ArrayList<>();
        for (int index = 0; index < normalizedFrameCount; index++) {
            double timestampSeconds = safeEndSecond * index / (normalizedFrameCount - 1);
            timestamps.add(roundSeconds(timestampSeconds));
        }
        return timestamps;
    }

    /** 从 ffmpeg 命令推导同目录或 PATH 中的 ffprobe 命令。 */
    private String ffprobeCommand() {
        Path ffmpegPath = Path.of(properties.ffmpegCommand());
        Path fileName = ffmpegPath.getFileName();
        if (fileName == null) {
            return "ffprobe";
        }
        String normalizedName = fileName.toString().toLowerCase(Locale.ROOT);
        String probeName = normalizedName.endsWith(".exe") ? "ffprobe.exe" : "ffprobe";
        Path parent = ffmpegPath.getParent();
        return parent == null ? probeName : parent.resolve(probeName).toString();
    }

    /** 格式化秒数参数，避免受本机小数分隔符影响 ffmpeg 命令。 */
    private String formatSeconds(double seconds) {
        return String.format(Locale.ROOT, "%.3f", Math.max(0D, seconds));
    }

    /** 对日志和资源元数据中的秒数做轻量归一化，保留 3 位小数。 */
    private double roundSeconds(double seconds) {
        return Math.round(Math.max(0D, seconds) * 1000D) / 1000D;
    }

    /** 调用 ffmpeg 抽取视频音频轨道，返回命令诊断输出供日志分析。 */
    private String extractAudio(Path videoFile, Path audioFile) throws IOException, InterruptedException {
        List<String> command = List.of(
                properties.ffmpegCommand(),
                "-y",
                "-i",
                videoFile.toString(),
                "-vn",
                "-ac",
                "1",
                "-ar",
                "16000",
                "-f",
                "mp3",
                audioFile.toString()
        );
        return runCommand(command, "ffmpeg 执行超时");
    }

    /** 执行 ffmpeg 命令，失败时抛出带诊断输出的异常。 */
    private String runCommand(List<String> command, String timeoutMessage) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        boolean finished = process.waitFor(properties.timeoutSeconds(), TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IOException(timeoutMessage);
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.exitValue() != 0) {
            throw new IOException("ffmpeg 执行失败：" + previewForLog(output));
        }
        return output;
    }

    /** 构造视频附件基础上下文，说明第一版视频处理的能力边界。 */
    private String buildReceivedContextText(String fileName, String contentType, long fileSize) {
        return "用户上传了一个视频附件。当前版本已保存原始视频文件，并会尝试抽取音频进行 ASR 转写和在视频全时长内均匀抽取关键帧供视觉模型理解。" + System.lineSeparator()
                + "文件名：" + fileName + System.lineSeparator()
                + "类型：" + contentType + System.lineSeparator()
                + "大小：" + fileSize + " bytes";
    }

    /** 生成关键帧上下文说明，让 LLM 知道后续多图输入来自视频抽帧。 */
    private String frameContextText(List<DerivedResource> frameResources) {
        if (frameResources == null || frameResources.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        builder.append(System.lineSeparator()).append("视频关键帧：已抽取 ").append(frameResources.size()).append(" 张图片，后续图片输入来自该视频全时长内的均匀抽帧。");
        for (DerivedResource frame : frameResources) {
            builder.append(System.lineSeparator())
                    .append("- 帧 ").append(frame.index())
                    .append("，约 ").append(frame.timestampSeconds()).append(" 秒，文件名：")
                    .append(frame.fileName());
        }
        return builder.toString();
    }

    /** 按配置保留一份抽取出的音频，方便开发阶段人工确认 ffmpeg 输出是否符合预期。 */
    private void preserveExtractedAudioIfEnabled(Path audioFile, String sourceFileName) throws IOException {
        if (!properties.keepExtractedAudio()) {
            return;
        }
        Path debugDir = Path.of(properties.extractedAudioDir());
        Files.createDirectories(debugDir);
        String timestamp = DEBUG_TIMESTAMP_FORMATTER.format(LocalDateTime.now());
        Path targetPath = debugDir.resolve(timestamp + "-" + safeFileName(sourceFileName) + ".audio.mp3");
        Files.copy(audioFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
        log.info("视频抽取音频已保留，sourceFileName={}，path={}，bytes={}", sourceFileName, targetPath.toAbsolutePath(), Files.size(targetPath));
    }

    /** 开发阶段保留关键帧图片，方便人工确认抽帧间隔和画面质量。 */
    private void preserveExtractedFramesIfEnabled(List<Path> frames, String sourceFileName) throws IOException {
        if (!properties.keepExtractedFrames()) {
            return;
        }
        Path debugDir = Path.of(properties.extractedFrameDir());
        Files.createDirectories(debugDir);
        String timestamp = DEBUG_TIMESTAMP_FORMATTER.format(LocalDateTime.now());
        for (int index = 0; index < frames.size(); index++) {
            Path frame = frames.get(index);
            Path targetPath = debugDir.resolve(timestamp + "-" + safeFileName(sourceFileName) + "-frame-" + String.format("%03d", index + 1) + ".jpg");
            Files.copy(frame, targetPath, StandardCopyOption.REPLACE_EXISTING);
            log.info("视频关键帧已保留，sourceFileName={}，path={}，bytes={}", sourceFileName, targetPath.toAbsolutePath(), Files.size(targetPath));
        }
    }

    /** 根据原始文件名选择临时视频后缀，帮助 ffmpeg 更稳定识别容器格式。 */
    private String extensionFor(String fileName, String fallback) {
        if (fileName == null || fileName.isBlank()) {
            return fallback;
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            return fallback;
        }
        String extension = fileName.substring(dotIndex).replaceAll("[^a-zA-Z0-9.]", "");
        return extension.isBlank() ? fallback : extension;
    }

    /** 将文件名转成适合作为调试文件名的一段文本。 */
    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "video";
        }
        String normalized = fileName.replace("\\", "/");
        return normalized.substring(normalized.lastIndexOf('/') + 1)
                .replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /** 生成关键帧资源日志摘要，方便联调时确认帧序号、时间戳和文件名。 */
    private String frameSummaryForLog(List<DerivedResource> resources) {
        if (resources == null || resources.isEmpty()) {
            return "[]";
        }
        return resources.stream()
                .map(resource -> "#" + resource.index() + "@" + resource.timestampSeconds() + "s:" + resource.fileName())
                .toList()
                .toString();
    }

    /** 构建短日志预览，避免 ffmpeg 输出过长刷屏。 */
    private String previewForLog(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.strip();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500) + "...";
    }

    /** 清理视频处理临时文件，失败只记录日志不影响主流程。 */
    private void deleteTempFile(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            log.warn("视频处理临时文件删除失败，path={}", path, error);
        }
    }

    /** 递归清理临时帧目录。 */
    private void deleteTempDirectory(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (var stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(this::deleteTempFile);
        } catch (IOException error) {
            log.warn("视频关键帧临时目录删除失败，path={}", directory, error);
        }
    }
}