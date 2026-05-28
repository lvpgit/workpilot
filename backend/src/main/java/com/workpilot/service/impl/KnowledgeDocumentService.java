package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.VectorStoreService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

@Service
public class KnowledgeDocumentService {
    private static final long MAX_UPLOAD_BYTES = 5 * 1024 * 1024;

    private final KnowledgeDocumentMapper mapper;
    private final AuditLogService auditLogService;
    private final ObjectStorageService objectStorageService;
    private final KnowledgeChunkService knowledgeChunkService;
    private final VectorStoreService vectorStoreService;
    private final KnowledgeIndexService knowledgeIndexService;

    public KnowledgeDocumentService(
            KnowledgeDocumentMapper mapper,
            AuditLogService auditLogService,
            ObjectStorageService objectStorageService,
            KnowledgeChunkService knowledgeChunkService,
            VectorStoreService vectorStoreService,
            KnowledgeIndexService knowledgeIndexService
    ) {
        this.mapper = mapper;
        this.auditLogService = auditLogService;
        this.objectStorageService = objectStorageService;
        this.knowledgeChunkService = knowledgeChunkService;
        this.vectorStoreService = vectorStoreService;
        this.knowledgeIndexService = knowledgeIndexService;

    }

    public List<KnowledgeDocument> findAll() {
        return mapper.findAll();
    }

    public Long create(CreateKnowledgeDocumentRequest request) {
        KnowledgeDocument param = KnowledgeDocument.
                builder().
                title(request.title()).
                category(request.category()).
                contentType(request.contentType()).
                status("DRAFT").
                build();

        mapper.insert(param);
        auditLogService.record(
                "知识文档创建",
                "知识文档",
                String.valueOf(param.getId()),
                "创建知识文档：%s".formatted(request.title())
        );
        return param.getId();
    }

    @Transactional
    public Long upload(String title, String category, MultipartFile file) {
        if (title == null || title.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档标题必填");
        }
        if (category == null || category.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档分类必填");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档文件必填");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(BAD_REQUEST, "上传文档大小不能超过 %d MB".formatted(MAX_UPLOAD_BYTES / (1024 * 1024)));
        }

        //调整文件名，避免路径穿越等安全问题，并且兼容不同操作系统的文件路径分隔符。
        String originalFileName = normalizeFileName(file.getOriginalFilename());
        //确定文件类型
        String contentType = resolveContentType(originalFileName);
        //构建对象键（minio存储路径及文件名）
        String objectKey = buildObjectKey(originalFileName);

        byte[] content = readContent(file);
        //todo 1.文档上传
        objectStorageService.upload(objectKey, content, normalizeMimeType(file.getContentType()));

        //插入数据库
        KnowledgeDocument document = KnowledgeDocument.builder()
                .title(title.trim())
                .category(category.trim())
                .contentType(contentType)
                .status("PARSED")
                .objectKey(objectKey)
                .fileName(originalFileName)
                .fileSize(file.getSize())
                .contentText(new String(content, StandardCharsets.UTF_8))
                .build();

        mapper.insert(document);
        //记录审计日志
        auditLogService.record(
                "知识文档上传",
                "知识文档",
                String.valueOf(document.getId()),
                "上传知识文档：%s".formatted(document.getTitle())
        );

        //todo 2.切分知识文档并存入数据库
        knowledgeChunkService.chunk(document);
        auditLogService.record(
                "知识文档分片",
                "知识文档",
                String.valueOf(document.getId()),
                "分片知识文档：%s".formatted(document.getTitle())
        );

        //todo 3.索引知识文档（embding并存入向量数据库）
        knowledgeIndexService.index(document.getId());
        return document.getId();
    }

    /*
     *  读取上传文件内容到字节数组，供后续存储和文本提取使用。
     * */
    private byte[] readContent(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "上传文档失败", e);
        }
    }

    /*
     *  解析上传文件类型，并返回对应的内容类型。
     * */
    private String resolveContentType(String fileName) {
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".md")) {
            return "MARKDOWN";
        }
        if (lowerName.endsWith(".txt")) {
            return "TEXT";
        }
        throw new ResponseStatusException(BAD_REQUEST, "仅支持.txt和.md格式的文档");
    }

    /*
     *  构建对象键（minio存储路径及文件名），确保文件名安全且不重复。
     * */
    private String buildObjectKey(String fileName) {
        String safeFileName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        return "knowledge/%s/%s-%s".formatted(LocalDate.now(), UUID.randomUUID(), safeFileName);
    }

    /*
     *  调整文件名，确保文件名安全且不重复。
     * */
    private String normalizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "document.txt";
        }
        return fileName.replace("\\", "/").substring(fileName.replace("\\", "/").lastIndexOf('/') + 1);
    }

    /*
     *  调整文件类型，确保文件类型安全。
     * */
    private String normalizeMimeType(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return "application/octet-stream";
        }
        return mimeType;
    }
}
