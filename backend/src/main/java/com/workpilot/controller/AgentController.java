package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * Agent 对话入口：负责参数校验并委托给服务层。
 */
@RestController
@RequestMapping("/agent")
@Tag(name = "Agent", description = "AI 对话入口") // 用于 OpenAPI/Swagger 文档生成，给接口添加描述信息。
public class AgentController {
    private final AgentService agentService;

    // 构造器注入让依赖显式且不可变，便于测试。
    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/chat")
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "AI 对话入口")
    public ApiResponse<AgentChatResponse> chat(@Valid @RequestBody AgentChatRequest request, HttpServletRequest httpRequest) {
        // @Valid 会触发 AgentChatRequest 上的约束校验（例如 @NotBlank）。
        return ApiResponse.ok(agentService.chat(request, currentSession(httpRequest).username()));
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
