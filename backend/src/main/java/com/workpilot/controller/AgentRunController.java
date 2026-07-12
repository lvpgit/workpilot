package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.dto.ImportAttachmentSegmentRequest;
import com.workpilot.pojo.dto.AgentRunResumeRequest;
import com.workpilot.pojo.vo.AgentRunStatusResponse;
import com.workpilot.pojo.vo.AgentRunSubmitResponse;
import com.workpilot.pojo.vo.AgentRunAttachmentDetailResponse;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.ImportAttachmentSegmentResponse;
import com.workpilot.service.impl.AgentAttachmentKnowledgeImportService;
import com.workpilot.service.impl.AgentAttachmentPersistenceService;
import com.workpilot.service.impl.AgentRunService;
import com.workpilot.service.impl.AgentRunService.AgentRunAttachmentContent;
import com.workpilot.service.impl.AgentChatAttachmentService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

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
    private final ObjectStorageService objectStorageService;
    private final DocumentParserService documentParserService;
    private final AgentAttachmentPersistenceService attachmentPersistenceService;
    private final AgentAttachmentKnowledgeImportService attachmentKnowledgeImportService;

    public AgentRunController(
            AgentRunService agentRunService,
            AgentChatAttachmentService attachmentService,
            ObjectStorageService objectStorageService,
            DocumentParserService documentParserService,
            AgentAttachmentPersistenceService attachmentPersistenceService,
            AgentAttachmentKnowledgeImportService attachmentKnowledgeImportService
    ) {
        this.agentRunService = agentRunService;
        this.attachmentService = attachmentService;
        this.objectStorageService = objectStorageService;
        this.documentParserService = documentParserService;
        this.attachmentPersistenceService = attachmentPersistenceService;
        this.attachmentKnowledgeImportService = attachmentKnowledgeImportService;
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

    /** 查询当前用户拥有的指定 run 附件详情，包含资源元数据和处理文本片段。 */
    @GetMapping("/{runId}/attachments")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    @Operation(summary = "查询 Agent 运行任务附件详情")
    public ApiResponse<List<AgentRunAttachmentDetailResponse>> listAttachments(
            @PathVariable Long runId,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(attachmentPersistenceService.listRunAttachmentDetails(runId, session.username()));
    }

    /** 将当前用户拥有的指定附件下全部文本片段导入知识库。 */
    @PostMapping("/{runId}/attachments/{attachmentId}/import-to-knowledge")
    @RequireRole({"ADMIN"})
    @Operation(summary = "将 Agent 附件整体导入知识库")
    public ApiResponse<ImportAttachmentSegmentResponse> importAttachmentToKnowledge(
            @PathVariable Long runId,
            @PathVariable Long attachmentId,
            @RequestBody(required = false) ImportAttachmentSegmentRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(attachmentKnowledgeImportService.importAttachment(runId, attachmentId, request, session.username()));
    }

    /** 将当前用户拥有的指定附件文本片段手动导入知识库。 */
    @PostMapping("/{runId}/attachments/segments/{segmentId}/import-to-knowledge")
    @RequireRole({"ADMIN"})
    @Operation(summary = "将 Agent 附件文本片段导入知识库")
    public ApiResponse<ImportAttachmentSegmentResponse> importAttachmentSegmentToKnowledge(
            @PathVariable Long runId,
            @PathVariable Long segmentId,
            @RequestBody(required = false) ImportAttachmentSegmentRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        return ApiResponse.ok(attachmentKnowledgeImportService.importSegment(runId, segmentId, request, session.username()));
    }

    /** 将当前用户拥有的一组附件文本片段合并导入知识库。 */
    @PostMapping("/{runId}/attachments/segments/import-to-knowledge")
    @RequireRole({"ADMIN"})
    @Operation(summary = "批量导入 Agent 附件文本片段到知识库")
    public ApiResponse<ImportAttachmentSegmentResponse> importAttachmentSegmentsToKnowledge(
            @PathVariable Long runId,
            @RequestBody(required = false) ImportAttachmentSegmentRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        List<Long> segmentIds = request == null ? List.of() : request.segmentIds();
        return ApiResponse.ok(attachmentKnowledgeImportService.importSegments(runId, segmentIds, request, session.username()));
    }

    /** 下载当前用户拥有的指定 run 附件内容，供历史会话附件预览和下载使用。 */
    @GetMapping("/{runId}/attachments/content")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    @Operation(summary = "下载 Agent 运行任务附件内容")
    public ResponseEntity<byte[]> downloadAttachmentContent(
            @PathVariable Long runId,
            @RequestParam String objectKey,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        AgentRunAttachmentContent attachment = agentRunService.resolveAttachmentContent(runId, session.username(), objectKey);
        byte[] content = objectStorageService.download(attachment.objectKey());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(attachment.fileName()))
                .contentType(parseMediaType(attachment.contentType()))
                .body(content);
    }


    /** 解析当前用户拥有的指定 run 文档附件，并返回浏览器可展示的纯文本预览。 */
    @GetMapping("/{runId}/attachments/preview-text")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    @Operation(summary = "预览 Agent 运行任务文档附件文本")
    public ResponseEntity<String> previewAttachmentText(
            @PathVariable Long runId,
            @RequestParam String objectKey,
            HttpServletRequest httpRequest
    ) {
        AuthSession session = currentSession(httpRequest);
        AgentRunAttachmentContent attachment = agentRunService.resolveAttachmentContent(runId, session.username(), objectKey);
        byte[] content = objectStorageService.download(attachment.objectKey());
        ParsedDocument parsedDocument = documentParserService.parse(attachment.fileName(), attachment.contentType(), content);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body(parsedDocument.contentText());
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

    /** 构建附件下载 Content-Disposition，兼容中文文件名。 */
    private String contentDisposition(String fileName) {
        String safeFileName = fileName == null || fileName.isBlank() ? "attachment" : fileName.replaceAll("[\\r\\n]", "_").replace("\"", "'");
        String encodedFileName = URLEncoder.encode(safeFileName, StandardCharsets.UTF_8).replace("+", "%20");
        return "inline; filename=\"" + safeFileName + "\"; filename*=UTF-8''" + encodedFileName;
    }

    /** 解析附件 MIME 类型，无法识别时按二进制流返回。 */
    private MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType == null || contentType.isBlank() ? MediaType.APPLICATION_OCTET_STREAM_VALUE : contentType);
        } catch (Exception error) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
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
