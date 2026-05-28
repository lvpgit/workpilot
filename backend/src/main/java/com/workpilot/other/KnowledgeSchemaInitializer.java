package com.workpilot.other;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeSchemaInitializer implements ApplicationRunner {
    private final KnowledgeDocumentMapper mapper;

    public KnowledgeSchemaInitializer(KnowledgeDocumentMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        mapper.ensureTable();
        mapper.ensureUploadColumns();
    }
}
