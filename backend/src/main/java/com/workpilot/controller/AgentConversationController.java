package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.vo.AgentConversationResponse;
import com.workpilot.pojo.vo.AgentRunHistoryResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentConversationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

@RestController
@RequestMapping("/agent/conversations")
@RequireRole({"ADMIN", "OPERATOR"})
@Tag(name = "Agent 会话", description = "Agent 会话创建与查询")
public class AgentConversationController {
    private final AgentConversationService conversationService;

    public AgentConversationController(AgentConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @PostMapping
    @Operation(summary = "创建 Agent 会话")
    public ApiResponse<AgentConversationResponse> create(HttpServletRequest request) {
        AuthSession session = currentSession(request);
        return ApiResponse.ok(AgentConversationResponse.from(
                conversationService.createConversation(session.username())
        ));
    }

    @GetMapping
    @Operation(summary = "查询当前用户的 Agent 会话")
    public ApiResponse<List<AgentConversationResponse>> list(HttpServletRequest request) {
        AuthSession session = currentSession(request);
        return ApiResponse.ok(
                conversationService.listActiveConversations(session.username())
                        .stream()
                        .map(AgentConversationResponse::from)
                        .toList()
        );
    }

    @DeleteMapping("/{conversationId}")
    @Operation(summary = "删除当前用户的 Agent 会话")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable String conversationId, HttpServletRequest request) {
        AuthSession session = currentSession(request);
        conversationService.deleteConversation(conversationId, session.username());
        return ApiResponse.ok(Map.of("deleted", true));
    }

    /**
     * 列出当前用户的历史会话记录。
     */
    @GetMapping("/{conversationId}/runs")
    @Operation(summary = "列出当前用户历史会话记录")
    public ApiResponse<List<AgentRunHistoryResponse>> listHistoryRuns(
            @PathVariable String conversationId,
            @RequestParam(defaultValue = "50") int limit,
            HttpServletRequest request
    ) {
        AuthSession session = currentSession(request);
        return ApiResponse.ok(
                conversationService.listHistoryRuns(conversationId, session.username(), limit)
        );
    }

    /**
     * 从权限拦截器写入的 request attribute 中读取当前登录会话。
     */
    private AuthSession currentSession(HttpServletRequest request) {
        Object session = request.getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE);
        if (session instanceof AuthSession authSession) {
            return authSession;
        }
        throw new ResponseStatusException(UNAUTHORIZED, "登录已过期，请重新登录");
    }
}
