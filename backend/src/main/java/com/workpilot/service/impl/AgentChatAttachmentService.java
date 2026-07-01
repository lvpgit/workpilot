package com.workpilot.service.impl;

import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

/**
 * Agent 聊天附件服务：负责解析本轮上传附件并生成临时 LLM 上下文。
 */
@Service
public class AgentChatAttachmentService {
    private static final int MAX_ATTACHMENT_COUNT = 3;
    private static final long MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024;
    private static final int MAX_CHARS_PER_ATTACHMENT = 6_000;
    private static final int MAX_TOTAL_ATTACHMENT_CHARS = 12_000;

    private final ObjectStorageService objectStorageService;
    private final DocumentParserService documentParserService;

    public AgentChatAttachmentService(
            ObjectStorageService objectStorageService,
            DocumentParserService documentParserService
    ) {
        this.objectStorageService = objectStorageService;
        this.documentParserService = documentParserService;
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
            validateUploadFile(file);
            byte[] content = readContent(file);
            String fileName = normalizeFileName(file.getOriginalFilename());
            String objectKey = buildObjectKey(fileName);
            ParsedDocument parsedDocument = documentParserService.parse(fileName, file.getContentType(), content);
            objectStorageService.upload(objectKey, content, normalizeMimeType(file.getContentType()));

            String parsedText = parsedDocument.contentText();
            int originalCharCount = parsedText.length();
            int allowedChars = Math.max(0, Math.min(MAX_CHARS_PER_ATTACHMENT, remainingChars));
            String contextText = parsedText.length() > allowedChars ? parsedText.substring(0, allowedChars) : parsedText;
            boolean truncated = contextText.length() < originalCharCount;
            remainingChars -= contextText.length();

            attachments.add(new AgentChatAttachment(
                    fileName,
                    parsedDocument.contentType(),
                    objectKey,
                    contextText,
                    originalCharCount,
                    truncated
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
                .filter(file -> file != null && !file.isEmpty())
                .toList();
    }

    /** 校验聊天附件是否存在且大小合规。 */
    private void validateUploadFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "附件文件不能为空");
        }
        if (file.getSize() > MAX_ATTACHMENT_BYTES) {
            throw new ResponseStatusException(BAD_REQUEST, "单个附件大小不能超过 %d MB".formatted(MAX_ATTACHMENT_BYTES / (1024 * 1024)));
        }
    }

    /** 读取附件字节内容，供对象存储和解析器共同使用。 */
    private byte[] readContent(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException error) {
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "读取聊天附件失败", error);
        }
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
