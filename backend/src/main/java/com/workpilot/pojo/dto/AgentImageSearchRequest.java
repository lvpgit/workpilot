package com.workpilot.pojo.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * Agent 图片资源检索请求：用于通过文本查询已索引的图片、PDF 页面图和视频帧。
 */
public record AgentImageSearchRequest(
        @NotBlank(message = "检索问题不能为空")
        String query,

        String conversationId,

        @Min(value = 1, message = "检索数量不能小于 1")
        @Max(value = 20, message = "检索数量不能大于 20")
        Integer limit
) {
}
