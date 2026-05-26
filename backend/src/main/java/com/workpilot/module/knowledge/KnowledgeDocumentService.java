package com.workpilot.module.knowledge;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class KnowledgeDocumentService {
    private final KnowledgeDocumentMapper mapper;

    public KnowledgeDocumentService(KnowledgeDocumentMapper mapper) {
        this.mapper = mapper;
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
        return param.getId();
    }
}

