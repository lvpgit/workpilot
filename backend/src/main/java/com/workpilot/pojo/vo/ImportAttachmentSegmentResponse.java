package com.workpilot.pojo.vo;

/**
 * 附件文本片段导入知识库响应：返回导入后的知识文档和版本信息。
 */
public record ImportAttachmentSegmentResponse(
        Long documentId,
        Long versionId,
        String title,
        String category,
        String importMode
) {
}
