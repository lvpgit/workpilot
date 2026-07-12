package com.workpilot.pojo.vo;

/**
 * Agent 图片资源检索结果：返回命中的图片资源元数据和向量相似度分数。
 */
public record AgentImageSearchResultResponse(
        Long attachmentId,
        Long runId,
        String conversationId,
        String fileName,
        String contentType,
        String objectKey,
        String source,
        String sourceType,
        Integer pageNumber,
        Double timestampSeconds,
        String visionSummary,
        Double score
) {
}
