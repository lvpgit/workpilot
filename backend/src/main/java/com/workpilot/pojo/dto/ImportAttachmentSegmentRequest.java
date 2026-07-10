package com.workpilot.pojo.dto;

import java.util.List;

/**
 * 附件文本片段导入知识库请求：允许前端覆盖默认标题和分类。
 */
public record ImportAttachmentSegmentRequest(
        String title,
        String category,
        List<Long> segmentIds,
        Long targetDocumentId
) {
}
