package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentRunAttachmentMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.pojo.dto.AgentDerivedAttachment;
import com.workpilot.pojo.entity.AgentAttachmentKnowledgeImport;
import com.workpilot.pojo.entity.AgentAttachmentSegment;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.entity.AgentRunAttachment;
import com.workpilot.pojo.vo.AgentAttachmentSegmentResponse;
import com.workpilot.pojo.vo.AgentRunAttachmentDetailResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * Agent 附件持久化服务：保存聊天附件资源和处理文本，并提供历史附件详情查询。
 */
@Service
@Slf4j
public class AgentAttachmentPersistenceService {
    private static final String SOURCE_TYPE_ORIGINAL = "ORIGINAL";
    private static final String SOURCE_TYPE_DERIVED = "DERIVED";

    private final AgentRunAttachmentMapper attachmentMapper;
    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;
    private final AgentAttachmentImageIndexService imageIndexService;

    public AgentAttachmentPersistenceService(
            AgentRunAttachmentMapper attachmentMapper,
            AgentRunMapper agentRunMapper,
            ObjectMapper objectMapper,
            AgentAttachmentImageIndexService imageIndexService
    ) {
        this.attachmentMapper = attachmentMapper;
        this.agentRunMapper = agentRunMapper;
        this.objectMapper = objectMapper;
        this.imageIndexService = imageIndexService;
    }

    /**
     * 将一次 Agent run 的附件资源和当前已生成的处理文本持久化到结构化表。
     */
    public void persistRunAttachments(
            Long runId,
            String conversationId,
            String ownerUsername,
            List<AgentChatAttachment> attachments
    ) {
        if (attachments == null || attachments.isEmpty()) {
            return;
        }
        int attachmentOrder = 0;
        for (AgentChatAttachment attachment : attachments) {
            AgentRunAttachment savedAttachment = buildOriginalAttachment(
                    runId,
                    conversationId,
                    ownerUsername,
                    attachment,
                    attachmentOrder
            );
            attachmentMapper.insertAttachment(savedAttachment);
            persistTextSegment(savedAttachment, segmentTypeFor(attachment), attachment.fileName(), attachment.contentText(), 0, attachment.charCount(), attachment.truncated());
            String visionSummary = normalizeText(attachment.visionSummary());
            persistTextSegment(savedAttachment, "vision_summary", attachment.fileName(), visionSummary, 1, visionSummary.length(), false);
            imageIndexService.submitImageAttachmentIndex(savedAttachment, visionSummary);
            persistDerivedAttachments(savedAttachment, attachment.derivedAttachments());
            attachmentOrder++;
        }
    }

    /**
     * 查询当前用户拥有的指定 run 附件详情，包含附件资源和文本片段。
     */
    public List<AgentRunAttachmentDetailResponse> listRunAttachmentDetails(Long runId, String currentUsername) {
        String ownerUsername = requireUsername(currentUsername);
        AgentRun run = agentRunMapper.findOwnedById(runId, ownerUsername);
        if (run == null) {
            throw new ResponseStatusException(NOT_FOUND, "Agent 运行任务不存在");
        }
        List<AgentRunAttachment> attachments = attachmentMapper.listAttachmentsByRun(runId, ownerUsername);
        Map<Long, AgentAttachmentKnowledgeImport> latestImportBySegment = latestImportBySegment(runId, ownerUsername);
        Map<Long, List<AgentAttachmentSegmentResponse>> segmentsByAttachment = attachmentMapper.listSegmentsByRun(runId, ownerUsername)
                .stream()
                .map(segment -> toSegmentResponse(segment, latestImportBySegment.get(segment.getId())))
                .collect(Collectors.groupingBy(AgentAttachmentSegmentResponse::attachmentId));
        return attachments.stream()
                .map(attachment -> toAttachmentResponse(attachment, segmentsByAttachment.getOrDefault(attachment.getId(), List.of())))
                .toList();
    }

    /** 查询指定 run 下每个附件文本片段最新的知识库导入记录。 */
    private Map<Long, AgentAttachmentKnowledgeImport> latestImportBySegment(Long runId, String ownerUsername) {
        return attachmentMapper.listKnowledgeImportsByRun(runId, ownerUsername)
                .stream()
                .collect(Collectors.toMap(
                        AgentAttachmentKnowledgeImport::getSegmentId,
                        knowledgeImport -> knowledgeImport,
                        (previous, current) -> current
                ));
    }

    /** 构建原始附件资源记录。 */
    private AgentRunAttachment buildOriginalAttachment(
            Long runId,
            String conversationId,
            String ownerUsername,
            AgentChatAttachment attachment,
            int attachmentOrder
    ) {
        return AgentRunAttachment.builder()
                .runId(runId)
                .conversationId(conversationId)
                .ownerUsername(ownerUsername)
                .sourceType(SOURCE_TYPE_ORIGINAL)
                .source("upload")
                .fileName(attachment.fileName())
                .contentType(attachment.contentType())
                .modality(attachment.modality())
                .objectKey(attachment.objectKey())
                .fileSize(attachment.fileSize())
                .status(attachment.status())
                .errorMessage(attachment.errorMessage())
                .sourceIndex(attachmentOrder)
                .metadataJson(toMetadataJson(Map.of(
                        "truncated", attachment.truncated(),
                        "charCount", attachment.charCount()
                )))
                .build();
    }

    /** 持久化原始附件下的派生资源，例如视频关键帧或 PDF 页面图。 */
    private void persistDerivedAttachments(AgentRunAttachment parentAttachment, List<AgentDerivedAttachment> derivedAttachments) {
        if (derivedAttachments == null || derivedAttachments.isEmpty()) {
            return;
        }
        for (AgentDerivedAttachment derived : derivedAttachments) {
            AgentRunAttachment savedDerived = AgentRunAttachment.builder()
                    .runId(parentAttachment.getRunId())
                    .conversationId(parentAttachment.getConversationId())
                    .ownerUsername(parentAttachment.getOwnerUsername())
                    .parentAttachmentId(parentAttachment.getId())
                    .sourceType(SOURCE_TYPE_DERIVED)
                    .source(derived.source())
                    .fileName(derived.fileName())
                    .contentType(derived.contentType())
                    .modality(derived.modality())
                    .objectKey(derived.objectKey())
                    .fileSize(0L)
                    .status("ready")
                    .sourceIndex(derived.index())
                    .timestampSeconds(derived.timestampSeconds())
                    .metadataJson(toMetadataJson(Map.of(
                            "parentObjectKey", parentAttachment.getObjectKey(),
                            "source", derived.source()
                    )))
                    .build();
            attachmentMapper.insertAttachment(savedDerived);
            String visionSummary = normalizeText(derived.visionSummary());
            persistTextSegment(
                    savedDerived,
                    "vision_summary",
                    derived.fileName(),
                    visionSummary,
                    derived.index(),
                    visionSummary.length(),
                    false
            );
            imageIndexService.submitImageAttachmentIndex(savedDerived, visionSummary);
        }
    }

    /** 保存单条附件处理文本；空文本不保存片段。 */
    private void persistTextSegment(
            AgentRunAttachment attachment,
            String segmentType,
            String title,
            String content,
            int sortOrder,
            int originalCharCount,
            boolean truncated
    ) {
        if (content == null || content.isBlank()) {
            return;
        }
        AgentAttachmentSegment segment = AgentAttachmentSegment.builder()
                .attachmentId(attachment.getId())
                .runId(attachment.getRunId())
                .conversationId(attachment.getConversationId())
                .ownerUsername(attachment.getOwnerUsername())
                .segmentType(segmentType)
                .title(title)
                .content(content)
                .charCount(content.length())
                .sortOrder(sortOrder)
                .metadataJson(toMetadataJson(Map.of(
                        "originalCharCount", originalCharCount,
                        "truncated", truncated
                )))
                .build();
        attachmentMapper.insertSegment(segment);
    }

    /** 根据附件模态和状态推断当前文本片段的来源类型。 */
    private String segmentTypeFor(AgentChatAttachment attachment) {
        String modality = attachment.modality() == null ? "" : attachment.modality().toLowerCase();
        String status = attachment.status() == null ? "" : attachment.status().toLowerCase();
        if ("image".equals(modality)) {
            return "ocr_text";
        }
        if ("audio".equals(modality)) {
            return "asr_transcript";
        }
        if ("video".equals(modality)) {
            return "asr_transcript";
        }
        if (status.contains("ocr")) {
            return "ocr_text";
        }
        return "parsed_text";
    }

    /** 将附件实体转换为详情响应。 */
    private AgentRunAttachmentDetailResponse toAttachmentResponse(
            AgentRunAttachment attachment,
            List<AgentAttachmentSegmentResponse> segments
    ) {
        return new AgentRunAttachmentDetailResponse(
                attachment.getId(),
                attachment.getRunId(),
                attachment.getConversationId(),
                attachment.getParentAttachmentId(),
                attachment.getSourceType(),
                attachment.getSource(),
                attachment.getFileName(),
                attachment.getContentType(),
                attachment.getModality(),
                attachment.getObjectKey(),
                attachment.getFileSize(),
                attachment.getStatus(),
                attachment.getErrorMessage(),
                attachment.getSourceIndex(),
                attachment.getTimestampSeconds(),
                attachment.getPageNumber(),
                attachment.getMetadataJson(),
                attachment.getCreatedAt(),
                segments
        );
    }

    /** 将附件文本片段实体转换为前端响应。 */
    private AgentAttachmentSegmentResponse toSegmentResponse(
            AgentAttachmentSegment segment,
            AgentAttachmentKnowledgeImport knowledgeImport
    ) {
        return new AgentAttachmentSegmentResponse(
                segment.getId(),
                segment.getAttachmentId(),
                segment.getRunId(),
                segment.getConversationId(),
                segment.getSegmentType(),
                segment.getTitle(),
                segment.getContent(),
                segment.getCharCount(),
                segment.getSortOrder(),
                segment.getPageNumber(),
                segment.getTimestampStartSeconds(),
                segment.getTimestampEndSeconds(),
                segment.getConfidence(),
                segment.getMetadataJson(),
                segment.getCreatedAt(),
                knowledgeImport != null,
                knowledgeImport == null ? null : knowledgeImport.getKnowledgeDocumentId(),
                knowledgeImport == null ? null : knowledgeImport.getKnowledgeDocumentVersionId(),
                knowledgeImport == null ? null : knowledgeImport.getImportMode(),
                knowledgeImport == null ? null : knowledgeImport.getCreatedAt()
        );
    }

    /** 将少量扩展元数据序列化为 JSON；失败时返回空对象避免影响主流程。 */
    private String toMetadataJson(Map<String, ?> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata == null ? Map.of() : metadata);
        } catch (JsonProcessingException error) {
            log.warn("Agent 附件元数据序列化失败，异常类型={}", error.getClass().getSimpleName());
            return "{}";
        }
    }

    /** 校验并规范化当前用户名。 */
    private String requireUsername(String currentUsername) {
        if (currentUsername == null || currentUsername.isBlank()) {
            throw new IllegalArgumentException("当前用户不能为空");
        }
        return currentUsername.trim();
    }

    /** 标准化可选文本字段，避免空摘要或空 OCR 文本触发空指针。 */
    private String normalizeText(String text) {
        return text == null ? "" : text;
    }
}
