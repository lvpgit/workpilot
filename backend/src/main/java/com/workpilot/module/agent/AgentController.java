package com.workpilot.module.agent;

import com.workpilot.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Agent 对话入口：负责参数校验并委托给服务层。 */
@RestController
@RequestMapping("/agent")
public class AgentController {
    private final AgentService agentService;

    // 构造器注入让依赖显式且不可变，便于测试。
    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/chat")
    public ApiResponse<AgentChatResponse> chat(@Valid @RequestBody AgentChatRequest request) {
        // @Valid 会触发 AgentChatRequest 上的约束校验（例如 @NotBlank）。
        return ApiResponse.ok(agentService.chat(request));
    }
}
