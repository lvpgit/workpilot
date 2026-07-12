package com.workpilot.service.impl;

import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.pojo.dto.AgentDerivedAttachment;
import com.workpilot.service.AsrService;
import com.workpilot.service.OcrService;
import com.workpilot.service.PdfVisionAttachmentService;
import com.workpilot.service.VideoProcessingService;
import com.workpilot.service.VisionSummaryService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

/**
 * Agent 聊天附件服务：负责保存本轮上传附件，并生成可透传给 ai-service 的附件上下文。
 */
@Service
public class AgentChatAttachmentService {
    private static final Logger log = LoggerFactory.getLogger(AgentChatAttachmentService.class);
    private static final int MAX_ATTACHMENT_COUNT = 3;
    private static final long MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024;
    private static final long MAX_VIDEO_ATTACHMENT_BYTES = 50 * 1024 * 1024;
    private static final int MAX_CHARS_PER_ATTACHMENT = 6_000;
    private static final int MAX_TOTAL_ATTACHMENT_CHARS = 12_000;

    private final ObjectStorageService objectStorageService;
    private final DocumentParserService documentParserService;
    private final OcrService ocrService;
    private final AsrService asrService;
    private final VideoProcessingService videoProcessingService;
    private final PdfVisionAttachmentService pdfVisionAttachmentService;
    private final VisionSummaryService visionSummaryService;

    public AgentChatAttachmentService(
            ObjectStorageService objectStorageService,
            DocumentParserService documentParserService,
            OcrService ocrService,
            AsrService asrService,
            VideoProcessingService videoProcessingService,
            PdfVisionAttachmentService pdfVisionAttachmentService,
            VisionSummaryService visionSummaryService
    ) {
        this.objectStorageService = objectStorageService;
        this.documentParserService = documentParserService;
        this.ocrService = ocrService;
        this.asrService = asrService;
        this.videoProcessingService = videoProcessingService;
        this.pdfVisionAttachmentService = pdfVisionAttachmentService;
        this.visionSummaryService = visionSummaryService;
    }

    /**
     * 解析并保存聊天附件，返回可透传给 ai-service 的附件上下文。
     *
     * @param files 上传附件列表
     * @return 附件解析上下文
     */
    public List<AgentChatAttachment> parseAndStore(List<MultipartFile> files) {
        List<MultipartFile> normalizedFiles = normalizeFiles(files);
        if (normalizedFiles.isEmpty()) {
            return List.of();
        }
        if (normalizedFiles.size() > MAX_ATTACHMENT_COUNT) {
            throw new ResponseStatusException(BAD_REQUEST, "单次最多上传 %d 个附件".formatted(MAX_ATTACHMENT_COUNT));
        }

        List<AgentChatAttachment> attachments = new ArrayList<>();
        int remainingChars = MAX_TOTAL_ATTACHMENT_CHARS;
        for (MultipartFile file : normalizedFiles) {
            String fileName = normalizeFileName(file.getOriginalFilename());
            String contentType = normalizeMimeType(file.getContentType());
            validateUploadFile(file, fileName, contentType);
            byte[] content = readContent(file, fileName);
            String objectKey = buildObjectKey(fileName);

            if (isSupportedImageAttachment(fileName, contentType)) {
                objectStorageService.upload(objectKey, content, contentType);
                OcrService.OcrResult ocrResult = ocrService.extractText(fileName, contentType, content);
                VisionSummaryService.VisionSummaryResult visionSummary = visionSummaryService.summarize(
                        fileName,
                        contentType,
                        content,
                        "image_upload",
                        0,
                        null
                );
                attachments.add(new AgentChatAttachment(
                        fileName,
                        contentType,
                        "image",
                        objectKey,
                        ocrResult.text(),
                        file.getSize(),
                        ocrResult.text().length(),
                        false,
                        ocrResult.status(),
                        ocrResult.errorMessage(),
                        List.of(),
                        visionSummary.text()
                ));
                continue;
            }

            if (isSupportedAudioAttachment(fileName, contentType)) {
                objectStorageService.upload(objectKey, content, contentType);
                AsrService.AsrResult asrResult = asrService.transcribe(fileName, contentType, content);
                attachments.add(new AgentChatAttachment(
                        fileName,
                        contentType,
                        "audio",
                        objectKey,
                        asrResult.text(),
                        file.getSize(),
                        asrResult.text().length(),
                        false,
                        asrResult.status(),
                        asrResult.errorMessage()
                ));
                continue;
            }

            if (isSupportedVideoAttachment(fileName, contentType)) {
                objectStorageService.upload(objectKey, content, contentType);
                VideoProcessingService.VideoResult videoResult = videoProcessingService.process(fileName, contentType, content);
                List<AgentDerivedAttachment> derivedAttachments = storeDerivedAttachments(videoResult.derivedResources());
                attachments.add(new AgentChatAttachment(
                        fileName,
                        contentType,
                        "video",
                        objectKey,
                        videoResult.text(),
                        file.getSize(),
                        videoResult.text().length(),
                        false,
                        videoResult.status(),
                        videoResult.errorMessage(),
                        derivedAttachments
                ));
                continue;
            }

            ParsedDocument parsedDocument = parseAttachment(fileName, contentType, content);
            List<AgentDerivedAttachment> derivedAttachments = storeDerivedAttachments(
                    pdfVisionAttachmentService.extractVisionPages(fileName, contentType, content)
            );
            objectStorageService.upload(objectKey, content, contentType);

            String parsedText = parsedDocument.contentText();
            int originalCharCount = parsedText.length();
            int allowedChars = Math.max(0, Math.min(MAX_CHARS_PER_ATTACHMENT, remainingChars));
            String contextText = parsedText.length() > allowedChars ? parsedText.substring(0, allowedChars) : parsedText;
            boolean truncated = contextText.length() < originalCharCount;
            remainingChars -= contextText.length();

            attachments.add(new AgentChatAttachment(
                    fileName,
                    parsedDocument.contentType(),
                    classifyTextualModality(fileName, parsedDocument.contentType()),
                    objectKey,
                    contextText,
                    file.getSize(),
                    originalCharCount,
                    truncated,
                    truncated ? "truncated" : "parsed",
                    "",
                    derivedAttachments
            ));
        }
        return List.copyOf(attachments);
    }

    /** 过滤空列表并去掉未选择的空文件项。 */
    private List<MultipartFile> normalizeFiles(List<MultipartFile> files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        return files.stream()
                .filter(file -> file != null)
                .toList();
    }

    /** 校验聊天附件是否存在且大小合规，视频附件使用独立上限，便于后续接入抽帧/抽音频。 */
    private void validateUploadFile(MultipartFile file, String fileName, String contentType) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "附件 %s 为空，请重新选择文件".formatted(fileName));
        }
        long maxBytes = isSupportedVideoAttachment(fileName, contentType) ? MAX_VIDEO_ATTACHMENT_BYTES : MAX_ATTACHMENT_BYTES;
        if (file.getSize() > maxBytes) {
            throw new ResponseStatusException(
                    BAD_REQUEST,
                    "附件 %s 超过大小限制，单个附件最大 %d MB".formatted(fileName, maxBytes / (1024 * 1024))
            );
        }
    }

    /** 读取附件字节内容，供对象存储和解析器共同使用。 */
    private byte[] readContent(MultipartFile file, String fileName) {
        try {
            return file.getBytes();
        } catch (IOException error) {
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "读取附件 %s 失败，请重新上传".formatted(fileName), error);
        }
    }

    /** 判断附件是否是当前聊天链路支持的图片类型。 */
    private boolean isSupportedImageAttachment(String fileName, String mimeType) {
        String normalizedMimeType = normalizeMimeType(mimeType).toLowerCase(Locale.ROOT);
        String normalizedFileName = fileName.toLowerCase(Locale.ROOT);
        return normalizedMimeType.equals("image/png")
                || normalizedMimeType.equals("image/jpeg")
                || normalizedMimeType.equals("image/jpg")
                || normalizedMimeType.equals("image/webp")
                || normalizedFileName.endsWith(".png")
                || normalizedFileName.endsWith(".jpg")
                || normalizedFileName.endsWith(".jpeg")
                || normalizedFileName.endsWith(".webp");
    }

    /** 判断附件是否是当前聊天链路支持的音频类型。 */
    private boolean isSupportedAudioAttachment(String fileName, String mimeType) {
        String normalizedMimeType = normalizeMimeType(mimeType).toLowerCase(Locale.ROOT);
        String normalizedFileName = fileName.toLowerCase(Locale.ROOT);
        return normalizedMimeType.equals("audio/mpeg")
                || normalizedMimeType.equals("audio/mp3")
                || normalizedMimeType.equals("audio/wav")
                || normalizedMimeType.equals("audio/wave")
                || normalizedMimeType.equals("audio/x-wav")
                || normalizedMimeType.equals("audio/mp4")
                || normalizedMimeType.equals("audio/m4a")
                || normalizedMimeType.equals("audio/x-m4a")
                || normalizedFileName.endsWith(".mp3")
                || normalizedFileName.endsWith(".wav")
                || normalizedFileName.endsWith(".m4a");
    }

    /** 判断附件是否是当前聊天链路第一版支持接收的视频类型。 */
    private boolean isSupportedVideoAttachment(String fileName, String mimeType) {
        String normalizedMimeType = normalizeMimeType(mimeType).toLowerCase(Locale.ROOT);
        String normalizedFileName = fileName.toLowerCase(Locale.ROOT);
        return normalizedMimeType.equals("video/mp4")
                || normalizedMimeType.equals("video/webm")
                || normalizedMimeType.equals("video/quicktime")
                || normalizedMimeType.equals("video/x-msvideo")
                || normalizedFileName.endsWith(".mp4")
                || normalizedFileName.endsWith(".webm")
                || normalizedFileName.endsWith(".mov")
                || normalizedFileName.endsWith(".avi");
    }

    /** 上传视频关键帧、PDF 页图片等派生资源，并转换成可透传给 ai-service 的附件元数据。 */
    private List<AgentDerivedAttachment> storeDerivedAttachments(List<VideoProcessingService.DerivedResource> resources) {
        if (resources == null || resources.isEmpty()) {
            return List.of();
        }
        List<AgentDerivedAttachment> derivedAttachments = new ArrayList<>();
        for (VideoProcessingService.DerivedResource resource : resources) {
            if (resource == null || resource.content().length == 0) {
                continue;
            }
            String objectKey = buildObjectKey(resource.fileName());
            objectStorageService.upload(objectKey, resource.content(), resource.contentType());
            log.info(
                    "派生附件已上传，fileName={}，source={}，index={}，timestampSeconds={}，contentType={}，bytes={}，objectKey={}",
                    resource.fileName(),
                    resource.source(),
                    resource.index(),
                    resource.timestampSeconds(),
                    resource.contentType(),
                    resource.content().length,
                    objectKey
            );
            derivedAttachments.add(new AgentDerivedAttachment(
                    resource.fileName(),
                    resource.contentType(),
                    resource.modality(),
                    objectKey,
                    resource.source(),
                    resource.index(),
                    resource.timestampSeconds(),
                    summarizeDerivedResource(resource).text()
            ));
        }
        return List.copyOf(derivedAttachments);
    }

    /** 为派生图片资源生成视觉摘要；失败时返回空摘要，不影响附件上传和 Agent 主流程。 */
    private VisionSummaryService.VisionSummaryResult summarizeDerivedResource(VideoProcessingService.DerivedResource resource) {
        if (!"image".equalsIgnoreCase(resource.modality())) {
            return VisionSummaryService.VisionSummaryResult.skipped();
        }
        return visionSummaryService.summarize(
                resource.fileName(),
                resource.contentType(),
                resource.content(),
                resource.source(),
                resource.index(),
                resource.timestampSeconds()
        );
    }

    /** 根据文本类附件的 MIME 和扩展名归类模态，供 ai-service 构建统一附件上下文。 */
    private String classifyTextualModality(String fileName, String mimeType) {
        String normalizedMimeType = normalizeMimeType(mimeType).toLowerCase(Locale.ROOT);
        String normalizedFileName = fileName.toLowerCase(Locale.ROOT);
        if (normalizedMimeType.startsWith("text/") || normalizedFileName.endsWith(".txt") || normalizedFileName.endsWith(".md") || normalizedFileName.endsWith(".csv")) {
            return "text";
        }
        return "document";
    }

    /** 调用文档解析器解析聊天附件，并把解析错误转换成面向附件上传的提示。 */
    private ParsedDocument parseAttachment(String fileName, String mimeType, byte[] content) {
        try {
            return documentParserService.parse(fileName, mimeType, content);
        } catch (ResponseStatusException error) {
            throw new ResponseStatusException(
                    error.getStatusCode(),
                    buildAttachmentParseErrorMessage(fileName, error.getReason()),
                    error
            );
        } catch (RuntimeException error) {
            throw new ResponseStatusException(
                    BAD_REQUEST,
                    "附件 %s 解析失败，请确认文件未损坏且格式受支持".formatted(fileName),
                    error
            );
        }
    }

    /** 根据底层解析器错误生成更容易被前端用户理解的附件错误提示。 */
    private String buildAttachmentParseErrorMessage(String fileName, String reason) {
        String normalizedReason = reason == null ? "" : reason.trim();
        if (normalizedReason.contains("仅支持")) {
            return "附件 %s 格式暂不支持，当前仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv、.png、.jpg、.jpeg、.webp、.mp3、.wav、.m4a、.mp4、.webm、.mov、.avi".formatted(fileName);
        }
        if (normalizedReason.contains("未解析出有效文本")) {
            return "附件 %s 未解析出有效文本，请确认文档内容不是空文件或纯扫描件".formatted(fileName);
        }
        if (normalizedReason.isBlank()) {
            return "附件 %s 解析失败，请确认文件未损坏且格式受支持".formatted(fileName);
        }
        return "附件 %s 解析失败：%s".formatted(fileName, normalizedReason);
    }

    /** 构建聊天附件对象存储 key，避免不同上传互相覆盖。 */
    private String buildObjectKey(String fileName) {
        String safeFileName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        return "agent-attachments/%s/%s-%s".formatted(LocalDate.now(), UUID.randomUUID(), safeFileName);
    }

    /** 标准化上传文件名，去掉浏览器可能携带的客户端路径。 */
    private String normalizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "attachment.txt";
        }
        String normalized = fileName.replace("\\", "/");
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    /** 标准化 MIME 类型，避免对象存储收到空 content type。 */
    private String normalizeMimeType(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return "application/octet-stream";
        }
        return mimeType;
    }
}
