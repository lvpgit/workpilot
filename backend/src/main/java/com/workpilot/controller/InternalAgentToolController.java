package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.InternalAgentImageSearchRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AgentImageSearchResultResponse;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.AgentAttachmentImageSearchService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.impl.TicketService;
import com.workpilot.service.impl.TicketWriteService;
import com.workpilot.service.impl.AgentToolGrantService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** 内部工具入口。工单工具同时校验 AI 服务和本次执行的用户委托。 */
@RestController
@RequestMapping("/internal/agent-tools")
public class InternalAgentToolController {
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Agent-Token";
    private static final String AGENT_ATTACHMENT_PREFIX = "agent-attachments/";

    private final TicketService ticketService;
    private final TicketWriteService writes;
    private final AgentToolGrantService grants;
    private final ObjectStorageService objectStorageService;
    private final AgentAttachmentImageSearchService imageSearchService;
    private final String internalToken;

    public InternalAgentToolController(
            TicketService ticketService,
            TicketWriteService writes,
            AgentToolGrantService grants,
            ObjectStorageService objectStorageService,
            AgentAttachmentImageSearchService imageSearchService,
            @Value("${workpilot.agent-tool.internal-token}") String internalToken
    ) {
        this.ticketService = ticketService;
        this.writes = writes;
        this.grants = grants;
        this.objectStorageService = objectStorageService;
        this.imageSearchService = imageSearchService;
        this.internalToken = internalToken;
    }

    /**
     * 按本次委托查询工单工具权限。预检不签发或消耗一次性写入许可。
     * @param providedToken AI 服务令牌
     * @param grant 后端为当前执行签发的委托
     * @param ticketId 可选的目标工单 ID
     * @return 当前可用的工单工具名称列表
     */
    @GetMapping("/tickets/access")
    public ApiResponse<List<String>> ticketAccess(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestHeader(value = AgentToolGrantService.HEADER, required = false) String grant,
            @RequestParam(required = false) Long ticketId
    ) {
        verifyInternalToken(providedToken);
        return ApiResponse.ok(ticketService.availableTools(grants.requireOwner(grant), ticketId));
    }

    /**
     * 为 ai-service Agent 工具提供只读工单查询入口，避免 ai-service 直接访问业务数据库。
     */
    @GetMapping("/tickets/search")
    public ApiResponse<List<TicketResponse>> searchTickets(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestHeader(value = AgentToolGrantService.HEADER, required = false) String grant,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Long id
    ) {
        verifyInternalToken(providedToken);
        return ApiResponse.ok(ticketService.search(grants.requireOwner(grant), id, keyword, status, priority, limit));
    }

    /**
     * 为 ai-service 提供聊天附件原始内容下载入口，用于本地多模态图片转 base64。
     */
    @GetMapping("/attachments/content")
    public ResponseEntity<byte[]> downloadAttachmentContent(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestParam String objectKey,
            @RequestParam(required = false) String contentType
    ) {
        verifyInternalToken(providedToken);
        verifyAgentAttachmentKey(objectKey);
        byte[] content = objectStorageService.download(objectKey);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .contentType(parseMediaType(contentType))
                .body(content);
    }

    /**
     * 为 ai-service 提供文搜图内部入口，用于 Agent 主链路召回历史图片/PDF 页面图/视频帧。
     */
    @PostMapping("/attachments/image-search")
    public ApiResponse<List<AgentImageSearchResultResponse>> searchImageAttachments(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @Valid @RequestBody InternalAgentImageSearchRequest request
    ) {
        verifyInternalToken(providedToken);
        return ApiResponse.ok(imageSearchService.search(request.toSearchRequest(), request.ownerUsername()));
    }

    /**
     * 为 ai-service Agent 写操作工具提供内部工单创建入口，真实写库仍由 backend 业务服务完成。
     */
    @PostMapping("/tickets")
    public ApiResponse<Map<String, Long>> createTicket(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestHeader(value = AgentToolGrantService.HEADER, required = false) String grant,
            @Valid @RequestBody CreateTicketRequest request
    ) {
        verifyInternalToken(providedToken);
        var write = grants.requireCreate(grant, request);
        return ApiResponse.ok(Map.of("id", writes.create(write.actor(), write.approvalId(), request)));
    }

    /** 只向 Agent 返回业务结果和脱敏工单，不传递内部权限字段。 */
    public record StatusChangeResponse(boolean updated, TicketResponse ticket) {}

    /**
     * 为 ai-service Agent 更新工具提供工单更新入口，真实写库仍由 backend 业务服务完成。
     */
    @PatchMapping("/tickets/{id}/status")
    public ApiResponse<StatusChangeResponse> updateTicket(
            @RequestHeader(value = INTERNAL_TOKEN_HEADER, required = false) String providedToken,
            @RequestHeader(value = AgentToolGrantService.HEADER, required = false) String grant,
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketStatusRequest request) {
        verifyInternalToken(providedToken);
        var write = grants.requireChange(grant, id, request.status());
        // 只信任审批草稿中的版本，忽略工具请求中可能夹带的版本。
        var change = new UpdateTicketStatusRequest(request.status(), write.ticketVersion());
        var result = writes.changeStatus(write.actor(), write.approvalId(), id, change);
        return ApiResponse.ok(new StatusChangeResponse(result.updated(), TicketResponse.from(result.ticket())));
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

    /** 限制内部附件下载接口只能读取聊天附件目录，避免扩大对象存储读取范围。 */
    private void verifyAgentAttachmentKey(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件 objectKey 不能为空");
        }
        if (!objectKey.startsWith(AGENT_ATTACHMENT_PREFIX) || objectKey.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件 objectKey 不合法");
        }
    }

    /** 将可选 contentType 转成响应 MediaType，解析失败时降级为二进制流。 */
    private MediaType parseMediaType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(contentType);
        } catch (RuntimeException error) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
