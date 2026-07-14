package com.workpilot.pojo.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 内部 Agent 图片资源检索请求：供 ai-service 按用户边界查询已索引的多模态附件资源。
 */
public record InternalAgentImageSearchRequest(
        @NotBlank(message = "检索问题不能为空")
        String query,

        @NotBlank(message = "当前用户不能为空")
        String ownerUsername,

        String conversationId,

        @Min(value = 1, message = "检索数量不能小于 1")
        @Max(value = 20, message = "检索数量不能大于 20")
        Integer limit
) {
    /** 转为通用图片检索请求，复用公开调试接口的查询参数结构。 */
    public AgentImageSearchRequest toSearchRequest() {
        return new AgentImageSearchRequest(query, conversationId, limit);
    }
}
