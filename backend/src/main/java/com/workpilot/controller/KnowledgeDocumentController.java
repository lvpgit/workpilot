package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.impl.KnowledgeDocumentService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/knowledge/documents")
public class KnowledgeDocumentController {
    private final KnowledgeDocumentService service;

    public KnowledgeDocumentController(KnowledgeDocumentService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<KnowledgeDocument>> list() {
        return ApiResponse.ok(service.findAll());
    }

    @PostMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> create(@Valid @RequestBody CreateKnowledgeDocumentRequest request) {
        return ApiResponse.ok(Map.of("id", service.create(request)));
    }

    // 只接受 multipart/form-data 请求。由 consumers 属性指定。
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> upload(
            @RequestParam String title,
            @RequestParam String category,
            @RequestParam MultipartFile file
    ) {
        return ApiResponse.ok(Map.of("id", service.upload(title, category, file)));
    }

    @PostMapping(value = "/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> uploadVersion(
            @PathVariable Long id,
            @RequestParam MultipartFile file
    ) {
        return ApiResponse.ok(Map.of("versionId", service.uploadVersion(id, file)));
    }
}
