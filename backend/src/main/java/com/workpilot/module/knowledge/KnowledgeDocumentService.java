package com.workpilot.module.knowledge;

import com.workpilot.module.audit.AuditLogService;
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
        KnowledgeDocumentInsertParam param = new KnowledgeDocumentInsertParam(
                request.title(),
                request.category(),
                request.contentType()
        );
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
