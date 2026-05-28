package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.KnowledgeSearchRequest;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.impl.KnowledgeSearchService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/knowledge/search")
public class KnowledgeSearchController {
    private final KnowledgeSearchService service;

    public KnowledgeSearchController(KnowledgeSearchService service) {
        this.service = service;
    }

    @PostMapping
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    public ApiResponse<List<KnowledgeSearchResult>> search(@Valid @RequestBody KnowledgeSearchRequest request) {
        if (request.limit() == null) {
            return ApiResponse.ok(service.search(request.query()));
        }
        return ApiResponse.ok(service.search(request.query(), request.limit()));
    }
}
