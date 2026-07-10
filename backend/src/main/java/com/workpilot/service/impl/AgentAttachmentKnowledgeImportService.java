package com.workpilot.service.impl;

import com.workpilot.mapper.AgentRunAttachmentMapper;
import com.workpilot.pojo.dto.ImportAttachmentSegmentRequest;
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
        return importSegments(runId, List.of(segmentId), request, currentUsername);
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
        String ownerUsername = requireUsername(currentUsername);
        List<SegmentImportItem> items = loadImportItems(runId, segmentIds, ownerUsername);
        String title = normalizeTitle(request == null ? null : request.title(), items);
        String category = normalizeCategory(request == null ? null : request.category());
        String fileName = buildImportFileName(items);
        String content = buildImportContent(items);
        Map<String, String> metadata = buildImportMetadata(items);
        Long targetDocumentId = request == null ? null : request.targetDocumentId();
        if (targetDocumentId != null) {
            Long versionId = knowledgeDocumentService.importTextVersion(targetDocumentId, fileName, content, metadata);
            return new ImportAttachmentSegmentResponse(targetDocumentId, versionId, title, category, "VERSION");
        }
        Long documentId = knowledgeDocumentService.importText(title, category, fileName, content, metadata);
        return new ImportAttachmentSegmentResponse(documentId, null, title, category, "DOCUMENT");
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
