package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.mapper.KnowledgeDocumentVersionMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.pojo.vo.KnowledgeDocumentDetailResponse;
import com.workpilot.pojo.vo.KnowledgeVersionChunksResponse;
import com.workpilot.pojo.vo.KnowledgeVersionDiffItem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.pojo.vo.KnowledgeVersionDiffResponse;
import com.workpilot.service.VectorStoreService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import com.workpilot.service.parser.ParsedDocumentBlock;
import com.workpilot.service.parser.ParsedDocumentBlockType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

@Service
public class KnowledgeDocumentService {
    private static final long MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    private static final int DIFF_PREVIEW_MAX_CHARS = 240;

    private final KnowledgeDocumentMapper mapper;
    private final KnowledgeDocumentVersionMapper versionMapper;
    private final KnowledgeChunkMapper chunkMapper;
    private final AuditLogService auditLogService;
    private final ObjectStorageService objectStorageService;
    private final KnowledgeChunkService knowledgeChunkService;
    private final KnowledgeIndexService knowledgeIndexService;
    private final VectorStoreService vectorStoreService;
    private final DocumentParserService documentParserService;
    private final ObjectMapper objectMapper;

    public KnowledgeDocumentService(
            KnowledgeDocumentMapper mapper,
            KnowledgeDocumentVersionMapper versionMapper,
            KnowledgeChunkMapper chunkMapper,
            AuditLogService auditLogService,
            ObjectStorageService objectStorageService,
            KnowledgeChunkService knowledgeChunkService,
            KnowledgeIndexService knowledgeIndexService,
            VectorStoreService vectorStoreService,
            DocumentParserService documentParserService,
            ObjectMapper objectMapper
    ) {
        this.mapper = mapper;
        this.versionMapper = versionMapper;
        this.chunkMapper = chunkMapper;
        this.auditLogService = auditLogService;
        this.objectStorageService = objectStorageService;
        this.knowledgeChunkService = knowledgeChunkService;
        this.knowledgeIndexService = knowledgeIndexService;
        this.vectorStoreService = vectorStoreService;
        this.documentParserService = documentParserService;
        this.objectMapper = objectMapper;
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
     * 将外部产生的纯文本内容导入为新的知识文档，并复用现有切片和索引流程。
     *
     * @param title       知识文档标题
     * @param category    知识文档分类
     * @param fileName    作为对象存储文件名使用的文本文件名
     * @param contentText 待导入的纯文本内容
     * @param metadata    来源元数据，写入结构化解析块供后续追溯
     * @return 新建知识文档和版本 ID
     */
    @Transactional
    public ImportedKnowledgeText importText(String title, String category, String fileName, String contentText, Map<String, String> metadata) {
        if (title == null || title.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档标题必填");
        }
        if (category == null || category.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档分类必填");
        }
        if (contentText == null || contentText.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "导入文本不能为空");
        }

        UploadedKnowledgeFile uploadedFile = storeTextFile(fileName, contentText, metadata);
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
                "知识文档文本导入",
                "知识文档",
                String.valueOf(document.getId()),
                "导入知识文档：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
        return new ImportedKnowledgeText(document.getId(), version.getId());
    }

    /**
     * 将外部产生的纯文本内容导入为已有知识文档的新版本，并在索引成功后激活该版本。
     *
     * @param documentId  目标知识文档 ID
     * @param fileName    作为对象存储文件名使用的文本文件名
     * @param contentText 待导入的纯文本内容
     * @param metadata    来源元数据，写入结构化解析块供后续追溯
     * @return 新建知识文档版本 ID
     */
    @Transactional
    public Long importTextVersion(Long documentId, String fileName, String contentText, Map<String, String> metadata) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }
        if (contentText == null || contentText.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "导入文本不能为空");
        }
        KnowledgeDocument document = mapper.findById(documentId);
        if (document == null || document.getDeletedAt() != null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }
        if ("INACTIVE".equals(document.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "已停用文档不能导入新版本，请先启用文档");
        }

        UploadedKnowledgeFile uploadedFile = storeTextFile(fileName, contentText, metadata);
        int nextVersionNo = versionMapper.findMaxVersionNo(documentId) + 1;
        KnowledgeDocumentVersion version = buildVersion(documentId, nextVersionNo, uploadedFile);
        versionMapper.insert(version);

        knowledgeChunkService.chunk(document, version);
        knowledgeIndexService.indexVersion(version.getId());
        updateActiveFileSnapshot(documentId, uploadedFile);

        auditLogService.record(
                "知识文档附件片段导入新版本",
                "知识文档",
                String.valueOf(documentId),
                "导入附件片段为知识文档新版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
        return version.getId();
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
        if ("INACTIVE".equals(document.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "已停用文档不能上传新版本，请先启用文档");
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
     * 查询已软删除的知识文档，供管理员执行物理清理。
     *
     * @return 已软删除文档列表
     */
    public List<KnowledgeDocument> findDeletedDocuments() {
        return mapper.findDeleted();
    }

    /**
     * 物理清理已软删除的知识文档及其全部版本、切片、向量和对象存储文件。
     *
     * @param documentId 知识文档 ID
     */
    @Transactional
    public void purgeDocument(Long documentId) {
        KnowledgeDocument document = requireDocumentForPurge(documentId);
        List<KnowledgeDocumentVersion> versions = versionMapper.findByDocumentId(document.getId());

        vectorStoreService.purgeDocument(document.getId());
        for (KnowledgeDocumentVersion version : versions) {
            objectStorageService.delete(version.getObjectKey());
        }
        chunkMapper.deleteByDocumentId(document.getId());
        versionMapper.deleteByDocumentId(document.getId());
        mapper.deleteById(document.getId());
        auditLogService.record(
                "知识文档物理清理",
                "知识文档",
                String.valueOf(documentId),
                "物理清理知识文档：%s".formatted(document.getTitle())
        );
    }

    /**
     * 物理清理已软删除的知识文档版本及其切片、向量和对象存储文件。
     *
     * @param documentId 知识文档 ID
     * @param versionId  知识文档版本 ID
     */
    @Transactional
    public void purgeVersion(Long documentId, Long versionId) {
        KnowledgeDocument document = requireDocument(documentId);
        KnowledgeDocumentVersion version = requireVersion(versionId);
        assertVersionBelongsToDocument(document, version);
        assertVersionCanBePurged(document, version);

        vectorStoreService.purgeDocumentVersion(version.getId());
        objectStorageService.delete(version.getObjectKey());
        chunkMapper.deleteByDocumentVersionId(version.getId());
        versionMapper.deleteById(version.getId());
        auditLogService.record(
                "知识文档版本物理清理",
                "知识文档",
                String.valueOf(documentId),
                "物理清理知识文档版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
    }
    /**
     * 停用知识文档，使其全部版本不再参与知识库检索。
     *
     * @param documentId 知识文档 ID
     */
    @Transactional
    public void deactivateDocument(Long documentId) {
        KnowledgeDocument document = requireDocument(documentId);
        if ("INACTIVE".equals(document.getStatus())) {
            return;
        }

        mapper.updateStatus(documentId, "INACTIVE");
        vectorStoreService.deactivateDocument(documentId, "INACTIVE");
        auditLogService.record(
                "知识文档停用",
                "知识文档",
                String.valueOf(documentId),
                "停用知识文档：%s".formatted(document.getTitle())
        );
    }

    /**
     * 重新启用知识文档，使当前激活版本恢复参与检索。
     *
     * @param documentId 知识文档 ID
     */
    @Transactional
    public void activateDocument(Long documentId) {
        KnowledgeDocument document = requireDocument(documentId);
        if ("ACTIVE".equals(document.getStatus())) {
            return;
        }
        if (document.getActiveVersionId() == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档没有当前激活版本，不能启用");
        }
        KnowledgeDocumentVersion activeVersion = requireVersion(document.getActiveVersionId());
        assertVersionBelongsToDocument(document, activeVersion);
        assertVersionCanBeActivated(activeVersion);

        mapper.updateStatus(documentId, "ACTIVE");
        vectorStoreService.activateDocumentVersion(documentId, activeVersion.getId());
        auditLogService.record(
                "知识文档启用",
                "知识文档",
                String.valueOf(documentId),
                "启用知识文档：%s".formatted(document.getTitle())
        );
    }

    /**
     * 软删除知识文档，并将全部历史版本和向量 payload 标记为不可用。
     *
     * @param documentId 知识文档 ID
     */
    @Transactional
    public void deleteDocument(Long documentId) {
        KnowledgeDocument document = requireDocument(documentId);
        mapper.markDeleted(documentId);
        versionMapper.markDocumentVersionsDeleted(documentId);
        vectorStoreService.deleteDocument(documentId);
        auditLogService.record(
                "知识文档删除",
                "知识文档",
                String.valueOf(documentId),
                "删除知识文档：%s".formatted(document.getTitle())
        );
    }

    /**
     * 查询指定知识文档的全部版本，供前端展示版本历史。
     *
     * @param documentId 知识文档 ID
     * @return 版本列表，按版本号倒序排列
     */
    public List<KnowledgeDocumentVersion> listVersions(Long documentId) {
        KnowledgeDocument document = requireDocument(documentId);
        return versionMapper.findByDocumentId(document.getId());
    }

    /**
     * 查询知识文档详情和版本历史，供前端详情页一次性展示基础信息。
     *
     * @param documentId 知识文档 ID
     * @return 知识文档详情响应
     */
    public KnowledgeDocumentDetailResponse getDetail(Long documentId) {
        KnowledgeDocument document = requireDocument(documentId);
        return new KnowledgeDocumentDetailResponse(document, versionMapper.findByDocumentId(document.getId()));
    }

    /**
     * 查询指定文档版本的切片列表，供前端查看该版本的实际索引内容。
     *
     * @param documentId 知识文档 ID
     * @param versionId  知识文档版本 ID
     * @return 指定版本的切片响应
     */
    public KnowledgeVersionChunksResponse listVersionChunks(Long documentId, Long versionId) {
        KnowledgeDocument document = requireDocument(documentId);
        KnowledgeDocumentVersion version = requireVersion(versionId);
        assertVersionBelongsToDocument(document, version);
        return new KnowledgeVersionChunksResponse(document.getId(), version.getId(), chunkMapper.findByDocumentVersionId(version.getId()));
    }

    /**
     * 对比同一知识文档的两个版本切片，返回新增、删除、变更和未变更的切片摘要。
     *
     * @param documentId      知识文档 ID
     * @param baseVersionId   基准版本 ID
     * @param targetVersionId 目标版本 ID
     * @return 版本差异响应
     */
    public KnowledgeVersionDiffResponse compareVersions(Long documentId, Long baseVersionId, Long targetVersionId) {
        KnowledgeDocument document = requireDocument(documentId);
        KnowledgeDocumentVersion baseVersion = requireVersion(baseVersionId);
        KnowledgeDocumentVersion targetVersion = requireVersion(targetVersionId);
        assertVersionBelongsToDocument(document, baseVersion);
        assertVersionBelongsToDocument(document, targetVersion);
        requireDifferentVersions(baseVersionId, targetVersionId);

        List<KnowledgeChunk> baseChunks = chunkMapper.findByDocumentVersionId(baseVersion.getId());
        List<KnowledgeChunk> targetChunks = chunkMapper.findByDocumentVersionId(targetVersion.getId());
        Map<String, KnowledgeChunk> baseChunkMap = toChunkMap(baseChunks);
        Map<String, KnowledgeChunk> targetChunkMap = toChunkMap(targetChunks);
        List<KnowledgeVersionDiffItem> items = new ArrayList<>();
        int addedCount = 0;
        int removedCount = 0;
        int changedCount = 0;
        int unchangedCount = 0;

        for (Map.Entry<String, KnowledgeChunk> entry : targetChunkMap.entrySet()) {
            KnowledgeChunk targetChunk = entry.getValue();
            KnowledgeChunk baseChunk = baseChunkMap.get(entry.getKey());
            if (baseChunk == null) {
                addedCount++;
                items.add(toDiffItem("ADDED", entry.getKey(), null, targetChunk));
                continue;
            }
            if (sameChunkContent(baseChunk, targetChunk)) {
                unchangedCount++;
                items.add(toDiffItem("UNCHANGED", entry.getKey(), baseChunk, targetChunk));
            } else {
                changedCount++;
                items.add(toDiffItem("CHANGED", entry.getKey(), baseChunk, targetChunk));
            }
        }

        for (Map.Entry<String, KnowledgeChunk> entry : baseChunkMap.entrySet()) {
            if (!targetChunkMap.containsKey(entry.getKey())) {
                removedCount++;
                items.add(toDiffItem("REMOVED", entry.getKey(), entry.getValue(), null));
            }
        }

        return new KnowledgeVersionDiffResponse(
                document.getId(),
                baseVersion.getId(),
                targetVersion.getId(),
                baseChunks.size(),
                targetChunks.size(),
                addedCount,
                removedCount,
                changedCount,
                unchangedCount,
                items
        );
    }

    /**
     * 重试索引一个失败的知识文档版本，成功后该版本会重新成为当前激活版本。
     *
     * @param documentId 知识文档 ID
     * @param versionId  知识文档版本 ID
     */
    public void retryVersionIndex(Long documentId, Long versionId) {
        KnowledgeDocument document = requireDocument(documentId);
        KnowledgeDocumentVersion version = requireVersion(versionId);
        assertVersionBelongsToDocument(document, version);
        assertDocumentCanRetryIndex(document);
        assertVersionCanRetryIndex(version);

        knowledgeIndexService.indexVersion(version.getId());
        auditLogService.record(
                "知识文档版本重试索引",
                "知识文档",
                String.valueOf(documentId),
                "重试索引知识文档版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
    }

    /**
     * 将一个已索引的历史版本重新设为当前激活版本，并同步主文档快照和向量库激活标记。
     *
     * @param documentId 知识文档 ID
     * @param versionId  目标版本 ID
     */
    @Transactional
    public void activateVersion(Long documentId, Long versionId) {
        KnowledgeDocument document = requireDocument(documentId);
        if ("INACTIVE".equals(document.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "已停用文档不能切换版本，请先启用文档");
        }
        KnowledgeDocumentVersion version = requireVersion(versionId);
        assertVersionBelongsToDocument(document, version);
        assertVersionCanBeActivated(version);

        versionMapper.updateStatus(versionId, "INDEXED");
        mapper.activateVersion(documentId, versionId, "ACTIVE");
        mapper.updateActiveFileSnapshot(
                documentId,
                version.getContentType(),
                version.getObjectKey(),
                version.getFileName(),
                version.getFileSize(),
                version.getContentText()
        );
        versionMapper.archiveOtherVersions(documentId, versionId);
        vectorStoreService.activateDocumentVersion(documentId, versionId);

        auditLogService.record(
                "知识文档版本激活",
                "知识文档",
                String.valueOf(documentId),
                "激活知识文档版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
    }

    /**
     * 软删除一个非激活版本，保留版本记录但禁止后续回滚到该版本。
     *
     * @param documentId 知识文档 ID
     * @param versionId  目标版本 ID
     */
    @Transactional
    public void deleteVersion(Long documentId, Long versionId) {
        KnowledgeDocument document = requireDocument(documentId);
        KnowledgeDocumentVersion version = requireVersion(versionId);
        assertVersionBelongsToDocument(document, version);

        if (Objects.equals(document.getActiveVersionId(), versionId)) {
            throw new ResponseStatusException(BAD_REQUEST, "当前激活版本不能删除，请先切换到其他版本");
        }
        if ("DELETED".equals(version.getStatus())) {
            return;
        }

        versionMapper.markDeleted(versionId);
        auditLogService.record(
                "知识文档版本删除",
                "知识文档",
                String.valueOf(documentId),
                "删除知识文档历史版本：%s，版本：v%d".formatted(document.getTitle(), version.getVersionNo())
        );
    }


    /**
     * 校验知识文档当前状态是否允许重试索引，避免停用文档被重试动作重新激活。
     *
     * @param document 知识文档实体
     */
    private void assertDocumentCanRetryIndex(KnowledgeDocument document) {
        if ("INACTIVE".equals(document.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "已停用文档不能重试索引，请先启用文档");
        }
    }

    /**
     * 校验知识文档版本是否处于可重试的索引失败状态。
     *
     * @param version 知识文档版本实体
     */
    private void assertVersionCanRetryIndex(KnowledgeDocumentVersion version) {
        if (!"INDEX_FAILED".equals(version.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "只有索引失败的版本可以重试索引");
        }
    }

    /**
     * 校验两个版本 ID 不相同，避免无意义的自我对比。
     *
     * @param baseVersionId   基准版本 ID
     * @param targetVersionId 目标版本 ID
     */
    private void requireDifferentVersions(Long baseVersionId, Long targetVersionId) {
        if (Objects.equals(baseVersionId, targetVersionId)) {
            throw new ResponseStatusException(BAD_REQUEST, "请选择两个不同版本进行对比");
        }
    }

    /**
     * 将切片列表转为有序 Map，方便对两个版本的切片进行稳定对齐。
     *
     * @param chunks 切片列表
     * @return 以切片结构键为 key 的有序 Map
     */
    private Map<String, KnowledgeChunk> toChunkMap(List<KnowledgeChunk> chunks) {
        Map<String, KnowledgeChunk> chunkMap = new LinkedHashMap<>();
        for (KnowledgeChunk chunk : chunks) {
            chunkMap.put(buildChunkDiffKey(chunk), chunk);
        }
        return chunkMap;
    }

    /**
     * 构造版本对比使用的切片结构键，优先保持同一章节、类型和序号的切片互相对齐。
     *
     * @param chunk 知识切片
     * @return 切片结构键
     */
    private String buildChunkDiffKey(KnowledgeChunk chunk) {
        return "%s|%s|%s|%d".formatted(
                normalizeText(chunk.getHeadingPath()),
                normalizeText(chunk.getSectionTitle()),
                normalizeText(chunk.getChunkType()),
                chunk.getChunkIndex() == null ? -1 : chunk.getChunkIndex()
        );
    }

    /**
     * 根据切片内容是否一致判断两个版本中同一结构位置的切片是否发生变化。
     *
     * @param baseChunk   基准版本切片
     * @param targetChunk 目标版本切片
     * @return 内容标准化后是否一致
     */
    private boolean sameChunkContent(KnowledgeChunk baseChunk, KnowledgeChunk targetChunk) {
        return normalizeText(baseChunk.getContent()).equals(normalizeText(targetChunk.getContent()))
                && normalizeText(baseChunk.getHeadingPath()).equals(normalizeText(targetChunk.getHeadingPath()))
                && normalizeText(baseChunk.getSectionTitle()).equals(normalizeText(targetChunk.getSectionTitle()))
                && normalizeText(baseChunk.getChunkType()).equals(normalizeText(targetChunk.getChunkType()));
    }

    /**
     * 构造前端展示用的版本差异条目，避免直接返回完整长文本。
     *
     * @param changeType  变化类型
     * @param key         切片结构键
     * @param baseChunk   基准版本切片，可为空
     * @param targetChunk 目标版本切片，可为空
     * @return 版本差异条目
     */
    private KnowledgeVersionDiffItem toDiffItem(String changeType, String key, KnowledgeChunk baseChunk, KnowledgeChunk targetChunk) {
        KnowledgeChunk displayChunk = targetChunk != null ? targetChunk : baseChunk;
        return new KnowledgeVersionDiffItem(
                changeType,
                key,
                baseChunk == null ? null : baseChunk.getChunkIndex(),
                targetChunk == null ? null : targetChunk.getChunkIndex(),
                displayChunk == null ? null : displayChunk.getChunkType(),
                displayChunk == null ? null : displayChunk.getSectionTitle(),
                displayChunk == null ? null : displayChunk.getHeadingPath(),
                baseChunk == null ? null : baseChunk.getCharCount(),
                targetChunk == null ? null : targetChunk.getCharCount(),
                baseChunk == null ? null : preview(baseChunk.getContent()),
                targetChunk == null ? null : preview(targetChunk.getContent())
        );
    }

    /**
     * 生成短文本预览，避免版本对比接口返回过长内容。
     *
     * @param content 原始切片内容
     * @return 文本预览
     */
    private String preview(String content) {
        String normalized = normalizeText(content);
        if (normalized.length() <= DIFF_PREVIEW_MAX_CHARS) {
            return normalized;
        }
        return normalized.substring(0, DIFF_PREVIEW_MAX_CHARS) + "...";
    }

    /**
     * 标准化文本用于对比和展示，消除空白字符差异带来的噪声。
     *
     * @param text 原始文本
     * @return 标准化文本
     */
    private String normalizeText(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    /**
     * 查询并校验知识文档已软删除，只有软删除文档允许物理清理。
     *
     * @param documentId 知识文档 ID
     * @return 已软删除的知识文档实体
     */
    private KnowledgeDocument requireDocumentForPurge(Long documentId) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }
        KnowledgeDocument document = mapper.findById(documentId);
        if (document == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }
        if (document.getDeletedAt() == null && !"DELETED".equals(document.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "只有已软删除文档可以物理清理");
        }
        return document;
    }

    /**
     * 校验知识文档版本是否允许物理清理。
     *
     * @param document 知识文档实体
     * @param version  知识文档版本实体
     */
    private void assertVersionCanBePurged(KnowledgeDocument document, KnowledgeDocumentVersion version) {
        if (Objects.equals(document.getActiveVersionId(), version.getId())) {
            throw new ResponseStatusException(BAD_REQUEST, "当前激活版本不能物理清理，请先切换到其他版本");
        }
        if (!"DELETED".equals(version.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "只有已软删除版本可以物理清理");
        }
    }
    /**
     * 查询并校验知识文档存在且未被删除。
     *
     * @param documentId 知识文档 ID
     * @return 知识文档实体
     */
    private KnowledgeDocument requireDocument(Long documentId) {
        if (documentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档 ID 不能为空");
        }
        KnowledgeDocument document = mapper.findById(documentId);
        if (document == null || document.getDeletedAt() != null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不存在");
        }
        return document;
    }

    /**
     * 查询并校验知识文档版本存在。
     *
     * @param versionId 知识文档版本 ID
     * @return 知识文档版本实体
     */
    private KnowledgeDocumentVersion requireVersion(Long versionId) {
        if (versionId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "文档版本 ID 不能为空");
        }
        KnowledgeDocumentVersion version = versionMapper.findById(versionId);
        if (version == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本不存在");
        }
        return version;
    }

    /**
     * 校验版本是否归属于指定文档，防止跨文档误操作。
     *
     * @param document 知识文档实体
     * @param version  知识文档版本实体
     */
    private void assertVersionBelongsToDocument(KnowledgeDocument document, KnowledgeDocumentVersion version) {
        if (!Objects.equals(document.getId(), version.getDocumentId())) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本不属于当前文档");
        }
    }

    /**
     * 校验版本是否具备回滚激活条件。
     *
     * @param version 知识文档版本实体
     */
    private void assertVersionCanBeActivated(KnowledgeDocumentVersion version) {
        if ("DELETED".equals(version.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "已删除版本不能激活");
        }
        if (!"INDEXED".equals(version.getStatus()) && !"ARCHIVED".equals(version.getStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "只有已索引或已归档版本可以激活");
        }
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
                .parsedBlocksJson(uploadedFile.parsedBlocksJson())
                .build();
    }

    /**
     * 校验、读取、解析并上传知识文档文件，返回后续入库需要的文件快照。
     *
     * @param file 上传文件
     * @return 文件快照
     */
    private UploadedKnowledgeFile storeUploadedFile(MultipartFile file) {
        validateUploadFile(file);
        String originalFileName = normalizeFileName(file.getOriginalFilename());
        String objectKey = buildObjectKey(originalFileName);
        byte[] content = readContent(file);
        ParsedDocument parsedDocument = documentParserService.parse(originalFileName, file.getContentType(), content);
        objectStorageService.upload(objectKey, content, normalizeMimeType(file.getContentType()));
        return new UploadedKnowledgeFile(
                originalFileName,
                parsedDocument.contentType(),
                objectKey,
                file.getSize(),
                parsedDocument.contentText(),
                serializeParsedBlocks(parsedDocument.blocks())
        );
    }


    /**
     * 将纯文本写入对象存储并构造可被知识库切片使用的文件快照。
     *
     * @param fileName    文本文件名
     * @param contentText 文本内容
     * @param metadata    来源元数据
     * @return 文件快照
     */
    private UploadedKnowledgeFile storeTextFile(String fileName, String contentText, Map<String, String> metadata) {
        String normalizedFileName = normalizeFileName(fileName == null || fileName.isBlank() ? "agent-attachment-segment.md" : fileName);
        String objectKey = buildObjectKey(normalizedFileName);
        byte[] content = contentText.getBytes(StandardCharsets.UTF_8);
        objectStorageService.upload(objectKey, content, "text/markdown");
        List<ParsedDocumentBlock> blocks = List.of(ParsedDocumentBlock.headingAwareBlock(
                ParsedDocumentBlockType.PARAGRAPH,
                contentText,
                null,
                metadata == null ? null : metadata.get("headingPath")
        ));
        return new UploadedKnowledgeFile(
                normalizedFileName,
                "text/markdown",
                objectKey,
                (long) content.length,
                contentText,
                serializeParsedBlocks(blocks)
        );
    }


    /**
     * 将解析器输出的结构化 block 序列化为 JSON，供版本记录持久化和后续结构感知切片使用。
     *
     * @param blocks 结构化解析块列表
     * @return JSON 字符串
     */
    private String serializeParsedBlocks(List<ParsedDocumentBlock> blocks) {
        try {
            return objectMapper.writeValueAsString(blocks == null ? List.of() : blocks);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(INTERNAL_SERVER_ERROR, "文档结构化解析结果序列化失败", e);
        }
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
            String contentText,
            String parsedBlocksJson
    ) {
    }

    /**
     * 外部文本导入知识库后的文档和版本标识。
     *
     * @param documentId 知识文档 ID
     * @param versionId  知识文档版本 ID
     */
    public record ImportedKnowledgeText(
            Long documentId,
            Long versionId
    ) {
    }
}
