package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.dto.AgentRunResumeRequest;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentRunService;
import com.workpilot.service.impl.AgentChatAttachmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * Agent 异步运行入口：负责创建 run 任务和查询 run 状态。
 */
@RestController
@RequestMapping("/agent/runs")
@Tag(name = "Agent 运行任务", description = "Agent 异步运行任务创建与查询")
public class AgentRunController {
    private final AgentRunService agentRunService;
    private final AgentChatAttachmentService attachmentService;

    public AgentRunController(AgentRunService agentRunService, AgentChatAttachmentService attachmentService) {
        this.agentRunService = agentRunService;
        this.attachmentService = attachmentService;
    }

    @PostMapping
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "创建 Agent 异步运行任务")
    public ApiResponse<AgentRunSubmitResponse> submit(
            @Valid @RequestBody AgentChatRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(agentRunService.submitRun(request, session.username()));
    }


    /** 创建带附件的 Agent 异步运行任务，附件只参与本轮回答上下文。 */
    @PostMapping(value = "/with-attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "创建带附件的 Agent 异步运行任务")
    public ApiResponse<AgentRunSubmitResponse> submitWithAttachments(
            @RequestParam("conversationId") String conversationId,
            @RequestParam("message") String message,
            @RequestParam(value = "files", required = false) List<MultipartFile> files,
            HttpServletRequest httpRequest
    ) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "会话 ID 不能为空");
        }
        if (message == null || message.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "用户消息不能为空");
        }
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(agentRunService.submitRun(
                new AgentChatRequest(conversationId, message, attachmentService.parseAndStore(files)),
                session.username()
        ));
    }

    @GetMapping("/{runId}")
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "查询 Agent 异步运行任务状态(为轮询查询所提供)")
    public ApiResponse<AgentRunStatusResponse> getStatus(
            @PathVariable Long runId,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(agentRunService.getRunStatus(runId, session.username()));
    }

    @PostMapping("/{runId}/resume")
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "恢复等待人工确认的 Agent 运行任务")
    public ApiResponse<AgentRunSubmitResponse> resume(
            @PathVariable Long runId,
            @Valid @RequestBody AgentRunResumeRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(agentRunService.resumeRun(runId, request, session.username()));
    }

    @GetMapping("/{runId}/events")
    @Operation(summary = "订阅 Agent 异步运行任务 SSE 事件")
    public SseEmitter getEvents(
            @PathVariable Long runId,
            @RequestParam("token") String token
    ) {
        return agentRunService.openRunEvents(runId, token);
    }

    /** 从权限拦截器写入的 request attribute 中读取当前登录会话。 */
    private AuthSession currentSession(HttpServletRequest request) {
        Object session = request.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE);
        if (session instanceof AuthSession authSession) {
            return authSession;
        }
        throw new ResponseStatusException(UNAUTHORIZED, "登录已过期，请重新登录");
    }
}
