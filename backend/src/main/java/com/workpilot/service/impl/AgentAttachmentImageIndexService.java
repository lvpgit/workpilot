package com.workpilot.service.impl;

import com.workpilot.config.MultimodalEmbeddingProperties;
import com.workpilot.pojo.entity.AgentRunAttachment;
import com.workpilot.service.MultimodalEmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * Agent 附件图片索引服务：为原始图片、PDF 页面图和视频关键帧生成 image embedding 并写入 Qdrant。
 */
@Service
@Slf4j
public class AgentAttachmentImageIndexService {
    private final MultimodalEmbeddingProperties properties;
    private final ObjectStorageService objectStorageService;
    private final MultimodalEmbeddingService embeddingService;
    private final MultimodalAssetVectorStoreService vectorStoreService;
    private final TaskExecutor imageEmbeddingTaskExecutor;

    public AgentAttachmentImageIndexService(
            MultimodalEmbeddingProperties properties,
            ObjectStorageService objectStorageService,
            MultimodalEmbeddingService embeddingService,
            MultimodalAssetVectorStoreService vectorStoreService,
            @Qualifier("imageEmbeddingTaskExecutor") TaskExecutor imageEmbeddingTaskExecutor
    ) {
        this.properties = properties;
        this.objectStorageService = objectStorageService;
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
        this.imageEmbeddingTaskExecutor = imageEmbeddingTaskExecutor;
    }

    /**
     * 提交单个图片附件的异步索引任务；提交失败或不可索引时不阻断 Agent 附件持久化。
     *
     * @param attachment    已落库的原始图片或派生图片附件
     * @param visionSummary 已生成的视觉摘要，可为空
     */
    public void submitImageAttachmentIndex(AgentRunAttachment attachment, String visionSummary) {
        if (!properties.enabled()) {
            return;
        }
        if (!isIndexableImage(attachment)) {
            return;
        }
        try {
            Long attachmentId = attachment.getId();
            String fileName = attachment.getFileName();
            imageEmbeddingTaskExecutor.execute(() -> indexImageAttachment(attachment, visionSummary));
            log.info("Agent 图片附件向量索引任务已提交，attachmentId={}，fileName={}", attachmentId, fileName);
        } catch (RuntimeException error) {
            log.warn(
                    "Agent 图片附件向量索引任务提交失败，不阻断主流程，attachmentId={}，fileName={}，异常类型={}，message={}",
                    attachment.getId(),
                    attachment.getFileName(),
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
        }
    }

    /**
     * 执行单个图片附件索引；该方法应由后台线程调用，避免阻塞附件上传请求。
     *
     * @param attachment    已落库的原始图片或派生图片附件
     * @param visionSummary 已生成的视觉摘要，可为空
     */
    public void indexImageAttachment(AgentRunAttachment attachment, String visionSummary) {
        if (!properties.enabled()) {
            return;
        }
        if (!isIndexableImage(attachment)) {
            return;
        }
        try {
            log.info("Agent 图片附件向量索引开始，attachmentId={}，fileName={}", attachment.getId(), attachment.getFileName());
            byte[] content = objectStorageService.download(attachment.getObjectKey());
            MultimodalEmbeddingService.MultimodalEmbeddingResult embedding = embeddingService.embedImage(
                    attachment.getFileName(),
                    attachment.getContentType(),
                    content
            );
            if (!embedding.hasVector()) {
                log.info(
                        "Agent 图片附件向量索引跳过，attachmentId={}，status={}，message={}",
                        attachment.getId(),
                        embedding.status(),
                        embedding.errorMessage()
                );
                return;
            }
            vectorStoreService.upsertImageAsset(attachment, embedding.vector(), visionSummary);
            log.info("Agent 图片附件向量索引完成，attachmentId={}，fileName={}", attachment.getId(), attachment.getFileName());
        } catch (RuntimeException error) {
            log.warn(
                    "Agent 图片附件向量索引失败，不阻断主流程，attachmentId={}，fileName={}，异常类型={}，message={}",
                    attachment == null ? null : attachment.getId(),
                    attachment == null ? null : attachment.getFileName(),
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
        }
    }

    /** 判断附件是否是可写入多模态向量库的图片资源。 */
    private boolean isIndexableImage(AgentRunAttachment attachment) {
        if (attachment == null || attachment.getId() == null) {
            return false;
        }
        if (!"image".equalsIgnoreCase(attachment.getModality())) {
            return false;
        }
        if (attachment.getObjectKey() == null || attachment.getObjectKey().isBlank()) {
            return false;
        }
        String contentType = attachment.getContentType() == null ? "" : attachment.getContentType().toLowerCase(Locale.ROOT);
        return contentType.startsWith("image/");
    }
}
