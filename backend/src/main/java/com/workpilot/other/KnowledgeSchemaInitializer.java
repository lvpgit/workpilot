package com.workpilot.other;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeSchemaInitializer implements ApplicationRunner {
    private final KnowledgeDocumentMapper documentMapper;
    private final KnowledgeChunkMapper chunkMapper;

    public KnowledgeSchemaInitializer(KnowledgeDocumentMapper documentMapper, KnowledgeChunkMapper chunkMapper) {
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        documentMapper.ensureTable();
        ensureColumn("object_key", documentMapper::addObjectKeyColumn);
        ensureColumn("file_name", documentMapper::addFileNameColumn);
        ensureColumn("file_size", documentMapper::addFileSizeColumn);
        ensureColumn("content_text", documentMapper::addContentTextColumn);
        chunkMapper.ensureTable();
    }

    private void ensureColumn(String columnName, Runnable addColumn) {
        if (documentMapper.countColumn(columnName) == 0) {
            addColumn.run();
        }
    }
}
