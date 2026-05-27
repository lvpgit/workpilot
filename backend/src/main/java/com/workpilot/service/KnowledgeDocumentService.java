package com.workpilot.service;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class KnowledgeDocumentService {
    private final KnowledgeDocumentMapper mapper;
    private final AuditLogService auditLogService;

    public KnowledgeDocumentService(KnowledgeDocumentMapper mapper, AuditLogService auditLogService) {
        this.mapper = mapper;
        this.auditLogService = auditLogService;
    }

    public List<KnowledgeDocument> findAll() {
        return mapper.findAll();
    }

    public Long create(CreateKnowledgeDocumentRequest request) {
        KnowledgeDocument param = KnowledgeDocument.
                builder().
                title(request.title()).
                category(request.category()).
                contentType(request.contentType()).
                build();

        mapper.insert(param);
        auditLogService.record(
                "KNOWLEDGE_DOCUMENT_CREATED",
                "KNOWLEDGE_DOCUMENT",
                String.valueOf(param.getId()),
                "Created knowledge document: %s".formatted(request.title())
        );
        return param.getId();
    }
}
