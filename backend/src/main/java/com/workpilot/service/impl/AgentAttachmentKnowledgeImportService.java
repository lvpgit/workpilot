package com.workpilot.service.impl;

import com.workpilot.mapper.AgentRunAttachmentMapper;
import com.workpilot.pojo.dto.ImportAttachmentSegmentRequest;
import com.workpilot.pojo.entity.AgentAttachmentKnowledgeImport;
import com.workpilot.pojo.entity.AgentAttachmentSegment;
import com.workpilot.pojo.entity.AgentRunAttachment;
import com.workpilot.pojo.vo.ImportAttachmentSegmentResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * Agent 附件知识库导入服务：将历史附件处理文本手动转入知识库。
 */
@Service
public class AgentAttachmentKnowledgeImportService {
    private static final String DEFAULT_CATEGORY = "Agent附件";

    private final AgentRunAttachmentMapper attachmentMapper;
    private final KnowledgeDocumentService knowledgeDocumentService;

    public AgentAttachmentKnowledgeImportService(
            AgentRunAttachmentMapper attachmentMapper,
            KnowledgeDocumentService knowledgeDocumentService
    ) {
        this.attachmentMapper = attachmentMapper;
        this.knowledgeDocumentService = knowledgeDocumentService;
    }

    /**
     * 将当前用户拥有的指定附件文本片段导入为新的知识文档。
     *
     * @param runId           Agent run ID
     * @param segmentId       附件文本片段 ID
     * @param request         导入请求，可覆盖默认标题和分类
     * @param currentUsername 当前登录用户
     * @return 导入结果
     */
    public ImportAttachmentSegmentResponse importSegment(
            Long runId,
            Long segmentId,
            ImportAttachmentSegmentRequest request,
            String currentUsername
    ) {
        return importSegmentsInternal(runId, List.of(segmentId), request, currentUsername, "SEGMENT");
    }

    /**
     * 将当前用户拥有的指定附件下全部可用文本片段导入知识库。
     *
     * @param runId           Agent run ID
     * @param attachmentId    附件资源 ID
     * @param request         导入请求，可指定创建新文档或追加为已有文档新版本
     * @param currentUsername 当前登录用户
     * @return 导入结果
     */
    public ImportAttachmentSegmentResponse importAttachment(
            Long runId,
            Long attachmentId,
            ImportAttachmentSegmentRequest request,
            String currentUsername
    ) {
        String ownerUsername = requireUsername(currentUsername);
        requireAttachment(runId, attachmentId, ownerUsername);
        List<Long> segmentIds = attachmentMapper.listSegmentsByAttachment(attachmentId, ownerUsername)
                .stream()
                .filter(segment -> runId.equals(segment.getRunId()))
                .filter(segment -> segment.getContent() != null && !segment.getContent().isBlank())
                .map(AgentAttachmentSegment::getId)
                .toList();
        return importSegmentsInternal(runId, segmentIds, request, ownerUsername, "ATTACHMENT");
    }

    /**
     * 将当前用户拥有的一组附件文本片段合并导入为新的知识文档。
     *
     * @param runId           Agent run ID
     * @param segmentIds      附件文本片段 ID 列表
     * @param request         导入请求，可覆盖默认标题和分类
     * @param currentUsername 当前登录用户
     * @return 导入结果
     */
    public ImportAttachmentSegmentResponse importSegments(
            Long runId,
            List<Long> segmentIds,
            ImportAttachmentSegmentRequest request,
            String currentUsername
    ) {
        return importSegmentsInternal(runId, segmentIds, request, currentUsername, "SEGMENTS");
    }

    /**
     * 执行附件文本片段导入，并在导入成功后写入片段到知识文档版本的关系记录。
     *
     * @param runId           Agent run ID
     * @param segmentIds      附件文本片段 ID 列表
     * @param request         导入请求
     * @param currentUsername 当前登录用户
     * @param importScope     导入范围：ATTACHMENT、SEGMENT 或 SEGMENTS
     * @return 导入结果
     */
    private ImportAttachmentSegmentResponse importSegmentsInternal(
            Long runId,
            List<Long> segmentIds,
            ImportAttachmentSegmentRequest request,
            String currentUsername,
            String importScope
    ) {
        String ownerUsername = requireUsername(currentUsername);
        List<SegmentImportItem> items = loadImportItems(runId, segmentIds, ownerUsername);
        rejectAlreadyImportedSegments(runId, items, ownerUsername);
        String title = normalizeTitle(request == null ? null : request.title(), items);
        String category = normalizeCategory(request == null ? null : request.category());
        String fileName = buildImportFileName(items);
        String content = buildImportContent(items);
        Map<String, String> metadata = buildImportMetadata(items);
        Long targetDocumentId = request == null ? null : request.targetDocumentId();
        if (targetDocumentId != null) {
            Long versionId = knowledgeDocumentService.importTextVersion(targetDocumentId, fileName, content, metadata);
            recordKnowledgeImports(items, targetDocumentId, versionId, "VERSION", importScope, ownerUsername);
            return new ImportAttachmentSegmentResponse(targetDocumentId, versionId, title, category, "VERSION");
        }
        KnowledgeDocumentService.ImportedKnowledgeText imported = knowledgeDocumentService.importText(title, category, fileName, content, metadata);
        recordKnowledgeImports(items, imported.documentId(), imported.versionId(), "DOCUMENT", importScope, ownerUsername);
        return new ImportAttachmentSegmentResponse(imported.documentId(), imported.versionId(), title, category, "DOCUMENT");
    }

    /** 在导入前拦截已导入过的附件文本片段，避免重复沉淀同一份附件内容。 */
    private void rejectAlreadyImportedSegments(Long runId, List<SegmentImportItem> items, String ownerUsername) {
        List<Long> segmentIds = items.stream()
                .map(item -> item.segment().getId())
                .distinct()
                .toList();
        if (attachmentMapper.countImportedSegments(runId, ownerUsername, segmentIds) > 0) {
            throw new ResponseStatusException(BAD_REQUEST, "存在已导入的附件文本片段，请刷新附件详情后选择未导入片段");
        }
    }

    /** 将每个附件文本片段与导入后的知识文档版本建立关系记录。 */
    private void recordKnowledgeImports(
            List<SegmentImportItem> items,
            Long documentId,
            Long versionId,
            String importMode,
            String importScope,
            String ownerUsername
    ) {
        for (SegmentImportItem item : items) {
            attachmentMapper.insertKnowledgeImport(AgentAttachmentKnowledgeImport.builder()
                    .runId(item.segment().getRunId())
                    .conversationId(item.segment().getConversationId())
                    .ownerUsername(ownerUsername)
                    .attachmentId(item.segment().getAttachmentId())
                    .segmentId(item.segment().getId())
                    .knowledgeDocumentId(documentId)
                    .knowledgeDocumentVersionId(versionId)
                    .importMode(importMode)
                    .importScope(importScope)
                    .createdBy(ownerUsername)
                    .build());
        }
    }

    /** 加载并校验导入片段及其附件资源，保持用户传入顺序。 */
    private List<SegmentImportItem> loadImportItems(Long runId, List<Long> segmentIds, String ownerUsername) {
        if (segmentIds == null || segmentIds.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "请选择要导入的附件文本片段");
        }
        List<SegmentImportItem> items = new ArrayList<>();
        for (Long segmentId : segmentIds) {
            AgentAttachmentSegment segment = requireSegment(runId, segmentId, ownerUsername);
            AgentRunAttachment attachment = requireAttachment(runId, segment.getAttachmentId(), ownerUsername);
            items.add(new SegmentImportItem(attachment, segment));
        }
        return items;
    }

    /** 查询并校验附件文本片段属于当前用户和指定 run。 */
    private AgentAttachmentSegment requireSegment(Long runId, Long segmentId, String ownerUsername) {
        if (runId == null || segmentId == null) {
            throw new ResponseStatusException(BAD_REQUEST, "runId 和 segmentId 不能为空");
        }
        AgentAttachmentSegment segment = attachmentMapper.findSegmentByIdForRunOwner(runId, segmentId, ownerUsername);
        if (segment == null) {
            throw new ResponseStatusException(NOT_FOUND, "附件文本片段不存在");
        }
        if (segment.getContent() == null || segment.getContent().isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "附件文本片段内容为空，不能导入知识库");
        }
        return segment;
    }

    /** 查询并校验附件资源属于当前用户和指定 run。 */
    private AgentRunAttachment requireAttachment(Long runId, Long attachmentId, String ownerUsername) {
        AgentRunAttachment attachment = attachmentMapper.findAttachmentByIdForRunOwner(runId, attachmentId, ownerUsername);
        if (attachment == null) {
            throw new ResponseStatusException(NOT_FOUND, "附件资源不存在");
        }
        return attachment;
    }

    /** 规范化导入标题；前端未传时按附件名和片段类型生成默认标题。 */
    private String normalizeTitle(String title, List<SegmentImportItem> items) {
        if (title != null && !title.isBlank()) {
            return title.trim();
        }
        SegmentImportItem firstItem = items.get(0);
        String attachmentName = firstItem.attachment().getFileName() == null || firstItem.attachment().getFileName().isBlank()
                ? "附件"
                : firstItem.attachment().getFileName();
        if (items.size() == 1) {
            return "附件片段：" + attachmentName + " / " + segmentTypeLabel(firstItem.segment().getSegmentType());
        }
        return "附件片段合集：" + attachmentName + " 等 " + items.size() + " 段";
    }

    /** 规范化导入分类；前端未传时使用默认分类。 */
    private String normalizeCategory(String category) {
        return category == null || category.isBlank() ? DEFAULT_CATEGORY : category.trim();
    }

    /** 构造导入知识库时保存到对象存储的文本文件名。 */
    private String buildImportFileName(List<SegmentImportItem> items) {
        SegmentImportItem firstItem = items.get(0);
        String baseName = firstItem.attachment().getFileName() == null || firstItem.attachment().getFileName().isBlank()
                ? "agent-attachment"
                : firstItem.attachment().getFileName();
        String suffix = items.size() == 1
                ? "-segment-" + items.get(0).segment().getId()
                : "-segments-" + items.size();
        return sanitizeFileName(baseName) + suffix + ".md";
    }

    /** 构造批量导入知识库的 Markdown 文本内容。 */
    private String buildImportContent(List<SegmentImportItem> items) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < items.size(); index++) {
            SegmentImportItem item = items.get(index);
            builder.append("## 片段 ").append(index + 1).append("：")
                    .append(segmentTypeLabel(item.segment().getSegmentType()))
                    .append("\n\n");
            builder.append("- 来源附件：").append(item.attachment().getFileName()).append("\n");
            builder.append("- 片段ID：").append(item.segment().getId()).append("\n\n");
            builder.append(item.segment().getContent().trim()).append("\n\n");
        }
        return builder.toString().trim();
    }

    /** 构造导入知识库的来源元数据，便于后续追溯该知识来自哪些 run 和附件片段。 */
    private Map<String, String> buildImportMetadata(List<SegmentImportItem> items) {
        SegmentImportItem firstItem = items.get(0);
        Map<String, String> metadata = new LinkedHashMap<>();
        putMetadata(metadata, "source", "agent_attachment_segment");
        putMetadata(metadata, "runId", firstItem.segment().getRunId());
        putMetadata(metadata, "conversationId", firstItem.segment().getConversationId());
        putMetadata(metadata, "attachmentId", firstItem.segment().getAttachmentId());
        putMetadata(metadata, "segmentIds", joinSegmentIds(items));
        putMetadata(metadata, "segmentCount", items.size());
        putMetadata(metadata, "segmentType", firstItem.segment().getSegmentType());
        putMetadata(metadata, "attachmentFileName", firstItem.attachment().getFileName());
        putMetadata(metadata, "attachmentObjectKey", firstItem.attachment().getObjectKey());
        putMetadata(metadata, "headingPath", "Agent附件 > 手动导入");
        return metadata;
    }

    /** 拼接导入片段 ID，便于写入元数据追溯来源。 */
    private String joinSegmentIds(List<SegmentImportItem> items) {
        return items.stream()
                .map(item -> String.valueOf(item.segment().getId()))
                .reduce((first, second) -> first + "," + second)
                .orElse("");
    }

    /** 将非空元数据写入 Map，避免结构化 block 序列化时出现 null 值。 */
    private void putMetadata(Map<String, String> metadata, String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            metadata.put(key, value.toString());
        }
    }

    /** 将附件片段类型转换为更适合知识文档标题的文案。 */
    private String segmentTypeLabel(String segmentType) {
        if ("ocr_text".equals(segmentType)) {
            return "OCR识别文本";
        }
        if ("asr_transcript".equals(segmentType)) {
            return "ASR转写文本";
        }
        if ("parsed_text".equals(segmentType)) {
            return "文档解析文本";
        }
        if ("vision_summary".equals(segmentType)) {
            return "视觉摘要";
        }
        return segmentType == null || segmentType.isBlank() ? "处理文本" : segmentType;
    }

    /** 清理文件名中的特殊字符，避免导入对象存储时生成不易读的路径。 */
    private String sanitizeFileName(String fileName) {
        return fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /** 校验并规范化当前用户名。 */
    private String requireUsername(String currentUsername) {
        if (currentUsername == null || currentUsername.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUsername.trim();
    }

    /** 附件资源和文本片段的组合，表示一个待导入知识库的片段来源。 */
    private record SegmentImportItem(
            AgentRunAttachment attachment,
            AgentAttachmentSegment segment
    ) {
    }
}
