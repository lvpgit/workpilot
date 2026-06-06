package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.TicketService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/internal/agent-tools")
public class InternalAgentToolController {
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Agent-Token";

    private final TicketService ticketService;
    private final String internalToken;

    public InternalAgentToolController(
            TicketService ticketService,
            @Value("${workpilot.agent-tool.internal-token}") String internalToken
    ) {
        this.ticketService = ticketService;
        this.internalToken = internalToken;
    }

    /**
     * 为 ai-service Agent 工具提供只读工单查询入口，避免 ai-service 直接访问业务数据库。
     */
    @GetMapping("/tickets/search")
    public ApiResponse<List<TicketResponse>> searchTickets(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) Integer limit
    ) {
        verifyInternalToken(providedToken);
        return ApiResponse.ok(ticketService.search(keyword, status, priority, limit));
    }

    /**
     * 校验内部 Agent 工具 token，防止该接口被普通前端请求绕过会话权限直接调用。
     */
    private void verifyInternalToken(String providedToken) {
        if (internalToken == null || internalToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "内部 Agent 工具 token 未配置");
        }
        if (providedToken == null || !internalToken.equals(providedToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "内部 Agent 工具 token 无效");
        }
    }
}
