package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.AgentImageSearchRequest;
import com.workpilot.pojo.vo.AgentImageSearchResultResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.service.impl.AgentAttachmentImageSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * Agent 附件检索入口：提供附件派生资源的调试检索能力。
 */
@RestController
@RequestMapping("/agent/attachments")
@Tag(name = "Agent 附件检索", description = "Agent 附件图片、页面图、视频帧等资源检索")
public class AgentAttachmentSearchController {
    private final AgentAttachmentImageSearchService imageSearchService;

    public AgentAttachmentSearchController(AgentAttachmentImageSearchService imageSearchService) {
        this.imageSearchService = imageSearchService;
    }

    /** 使用文本查询已索引的图片资源，主要用于验证多模态向量库是否可检索。 */
    @PostMapping("/image-search")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    @Operation(summary = "文搜图检索 Agent 附件图片资源")
    public ApiResponse<List<AgentImageSearchResultResponse>> searchImages(
            @Valid @RequestBody AgentImageSearchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(imageSearchService.search(request, session.username()));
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
