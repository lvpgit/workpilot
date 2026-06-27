package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.mapper.KnowledgeDocumentVersionMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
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
    private final KnowledgeDocumentVersionMapper versionMapper;
    private final AuditLogService auditLogService;
    private final ObjectStorageService objectStorageService;
    private final KnowledgeChunkService knowledgeChunkService;
    private final KnowledgeIndexService knowledgeIndexService;

    public KnowledgeDocumentService(
            KnowledgeDocumentMapper mapper,
            KnowledgeDocumentVersionMapper versionMapper,
            AuditLogService auditLogService,
            ObjectStorageService objectStorageService,
            KnowledgeChunkService knowledgeChunkService,
            KnowledgeIndexService knowledgeIndexService
    ) {
        this.mapper = mapper;
        this.versionMapper = versionMapper;
        this.auditLogService = auditLogService;
        this.objectStorageService = objectStorageService;
        this.knowledgeChunkService = knowledgeChunkService;
        this.knowledgeIndexService = knowledgeIndexService;
    }

    public List<KnowledgeDocument> findAll() {
        return mapper.findAll();
    }

    public Long create(CreateKnowledgeDocumentRequest request) {
        KnowledgeDocument param = KnowledgeDocument.builder()
                .title(request.title())
                .category(request.category())
                .contentType(request.contentType())
                .status("DRAFT")
                .build();

        mapper.insert(param);
        auditLogService.record(
                "知识文档创建",
                "知识文档",
                String.valueOf(param.getId()),
                "创建知识文档：%s".formatted(request.title())
        );
        return param.getId();
    }

    /**
     * 上传新知识文档，并创建第一个可索引版本。
     *
     * @param title    文档标题
     * @param category 文档分类
     * @param file     上传文件
     * @return 文档 ID
     */
    @Transactional
    public Long upload(String title, String category, MultipartFile file) {
        if (title == null || title.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档标题必填");
        }
        if (category == null || category.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档分类必填");
        }
        UploadedKnowledgeFile uploadedFile = storeUploadedFile(file);

        KnowledgeDocument document = KnowledgeDocument.builder()
                .title(title.trim())
                .category(category.trim())
                .contentType(uploadedFile.contentType())
                .status("UPLOADED")
                .objectKey(uploadedFile.objectKey())
                .fileName(uploadedFile.fileName())
                .fileSize(uploadedFile.fileSize())
                .contentText(uploadedFile.contentText())
                .build();
        mapper.insert(document);

        KnowledgeDocumentVersion version = buildVersion(document.getId(), 1, uploadedFile);
        versionMapper.insert(version);

        knowledgeChunkService.chunk(document, version);
        knowledgeIndexService.indexVersion(version.getId());
        updateActiveFileSnapshot(document.getId(), uploadedFile);

        auditLogService.record(
                "知识文档上传",
                "知识文档",
                String.valueOf(document.getId()),
                "上传知识文档：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
        return document.getId();
    }

    /**
     * 为已有知识文档上传新版本，索引成功后自动切换为当前激活版本。
     *
     * @param documentId 文档 ID
     * @param file       新版本文件
     * @return 新版本 ID
     */
    @Transactional
    public Long uploadVersion(Long documentId, MultipartFile file) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }
        KnowledgeDocument document = mapper.findById(documentId);
        if (document == null || document.getDeletedAt() != null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }

        UploadedKnowledgeFile uploadedFile = storeUploadedFile(file);
        int nextVersionNo = versionMapper.findMaxVersionNo(documentId) + 1;
        KnowledgeDocumentVersion version = buildVersion(documentId, nextVersionNo, uploadedFile);
        versionMapper.insert(version);

        knowledgeChunkService.chunk(document, version);
        knowledgeIndexService.indexVersion(version.getId());
        updateActiveFileSnapshot(documentId, uploadedFile);

        auditLogService.record(
                "知识文档版本上传",
                "知识文档",
                String.valueOf(documentId),
                "上传知识文档新版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
        return version.getId();
    }

    /**
     * 构造知识文档版本实体，初始状态为 DRAFT，后续由切片和索引流程推进状态。
     *
     * @param documentId     文档 ID
     * @param versionNo      版本号
     * @param uploadedFile   已存储的上传文件信息
     * @return 版本实体
     */
    private KnowledgeDocumentVersion buildVersion(Long documentId, int versionNo, UploadedKnowledgeFile uploadedFile) {
        return KnowledgeDocumentVersion.builder()
                .documentId(documentId)
                .versionNo(versionNo)
                .contentType(uploadedFile.contentType())
                .status("DRAFT")
                .objectKey(uploadedFile.objectKey())
                .fileName(uploadedFile.fileName())
                .fileSize(uploadedFile.fileSize())
                .contentText(uploadedFile.contentText())
                .build();
    }

    /**
     * 校验、读取并上传知识文档文件，返回后续入库需要的文件快照。
     *
     * @param file 上传文件
     * @return 文件快照
     */
    private UploadedKnowledgeFile storeUploadedFile(MultipartFile file) {
        validateUploadFile(file);
        String originalFileName = normalizeFileName(file.getOriginalFilename());
        String contentType = resolveContentType(originalFileName);
        String objectKey = buildObjectKey(originalFileName);
        byte[] content = readContent(file);
        objectStorageService.upload(objectKey, content, normalizeMimeType(file.getContentType()));
        return new UploadedKnowledgeFile(
                originalFileName,
                contentType,
                objectKey,
                file.getSize(),
                new String(content, StandardCharsets.UTF_8)
        );
    }

    /**
     * 校验上传文件是否存在、大小是否合规。
     *
     * @param file 上传文件
     */
    private void validateUploadFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档文件必填");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(BAD_REQUEST, "上传文档大小不能超过 %d MB".formatted(MAX_UPLOAD_BYTES / (1024 * 1024)));
        }
    }

    /**
     * 将主文档表中的文件信息更新为当前激活版本快照，供列表展示和旧代码兼容使用。
     *
     * @param documentId   文档 ID
     * @param uploadedFile 当前激活版本文件快照
     */
    private void updateActiveFileSnapshot(Long documentId, UploadedKnowledgeFile uploadedFile) {
        mapper.updateActiveFileSnapshot(
                documentId,
                uploadedFile.contentType(),
                uploadedFile.objectKey(),
                uploadedFile.fileName(),
                uploadedFile.fileSize(),
                uploadedFile.contentText()
        );
    }

    /**
     * 读取上传文件内容到字节数组，供后续存储和文本提取使用。
     *
     * @param file 上传文件
     * @return 文件字节数组
     */
    private byte[] readContent(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "上传文档失败", e);
        }
    }

    /**
     * 解析上传文件类型，并返回对应的内容类型。
     *
     * @param fileName 文件名
     * @return 内容类型
     */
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

    /**
     * 构建对象键，确保文件名安全且不重复。
     *
     * @param fileName 文件名
     * @return 对象存储 key
     */
    private String buildObjectKey(String fileName) {
        String safeFileName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        return "knowledge/%s/%s-%s".formatted(LocalDate.now(), UUID.randomUUID(), safeFileName);
    }

    /**
     * 标准化上传文件名，移除客户端路径信息。
     *
     * @param fileName 原始文件名
     * @return 安全文件名
     */
    private String normalizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "document.txt";
        }
        String normalized = fileName.replace("\\", "/");
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    /**
     * 标准化 MIME 类型，避免对象存储收到空类型。
     *
     * @param mimeType 原始 MIME 类型
     * @return MIME 类型
     */
    private String normalizeMimeType(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return "application/octet-stream";
        }
        return mimeType;
    }

    private record UploadedKnowledgeFile(
            String fileName,
            String contentType,
            String objectKey,
            Long fileSize,
            String contentText
    ) {
    }
}
