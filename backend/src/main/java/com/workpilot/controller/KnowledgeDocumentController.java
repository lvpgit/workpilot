package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.KnowledgeDocumentService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
}

