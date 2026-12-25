package com.workpilot.pojo.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.Map;

/** Agent 人工确认恢复请求 DTO：承载 approve、reject 或 edit 决策。 */
public record AgentRunResumeRequest(
        @NotBlank(message = "人工确认类型不能为空") String type,
        Map<String, Object> payload,
        String reason,
        @NotBlank(message = "审批编号不能为空") String approvalId
) {
}
