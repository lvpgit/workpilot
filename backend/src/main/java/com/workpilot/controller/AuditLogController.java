package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.vo.AuditLogResponse;
import com.workpilot.service.impl.AuditLogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/audit/logs")
public class AuditLogController {
    private final AuditLogService auditLogService;

    public AuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /** 读取最近 limit 条操作，传入 runId 时只返回该次运行的审计记录。 */
    @GetMapping
    @RequireRole({"ADMIN", "VIEWER"})
    public ApiResponse<List<AuditLogResponse>> list(@RequestParam(defaultValue = "50") int limit,
                                                 @RequestParam(required = false) Long runId) {
        return ApiResponse.ok(auditLogService.findRecent(limit, runId));
    }
}
