package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.impl.AgentService;
import com.workpilot.service.impl.KnowledgeSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Agent 对话入口：负责参数校验并委托给服务层。
 */
@RestController
@RequestMapping("/agent")
@Tag(name = "Agent", description = "AI 对话入口") // 用于 OpenAPI/Swagger 文档生成，给接口添加描述信息。
public class AgentController {
    private final AgentService agentService;
    private final KnowledgeSearchService knowledgeSearchService;

    // 构造器注入让依赖显式且不可变，便于测试。
    public AgentController(AgentService agentService,
                           KnowledgeSearchService knowledgeSearchService
    ) {
        this.agentService = agentService;
        this.knowledgeSearchService = knowledgeSearchService;
    }

    @PostMapping("/chat")
    @RequireRole({"ADMIN", "OPERATOR"})
    @Operation(summary = "AI 对话入口")
    public ApiResponse<AgentChatResponse> chat(@Valid @RequestBody AgentChatRequest request) {
        // @Valid 会触发 AgentChatRequest 上的约束校验（例如 @NotBlank）。
        return ApiResponse.ok(agentService.chat(request));
    }
}
