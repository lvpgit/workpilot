package com.workpilot.pojo.vo;

/**
 * Agent run 附件元数据响应：只描述附件，不包含解析后的正文内容。
 */
public record AgentRunAttachmentResponse(
        String fileName,
        String contentType,
        String objectKey,
        long fileSize,
        int charCount,
        boolean truncated
) {
}
