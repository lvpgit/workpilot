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
        ensureChunkColumn("chunk_type", chunkMapper::addChunkTypeColumn);
        ensureChunkColumn("section_title", chunkMapper::addSectionTitleColumn);
        ensureChunkColumn("heading_path", chunkMapper::addHeadingPathColumn);
        ensureChunkColumn("start_offset", chunkMapper::addStartOffsetColumn);
        ensureChunkColumn("end_offset", chunkMapper::addEndOffsetColumn);
        ensureChunkColumn("prev_chunk_index", chunkMapper::addPrevChunkIndexColumn);
        ensureChunkColumn("next_chunk_index", chunkMapper::addNextChunkIndexColumn);
        ensureChunkColumn("embedding_status", chunkMapper::addEmbeddingStatusColumn);
        ensureChunkColumn("vector_id", chunkMapper::addVectorIdColumn);
        ensureChunkColumn("indexed_at", chunkMapper::addIndexedAtColumn);
    }

    private void ensureColumn(String columnName, Runnable addColumn) {
        if (documentMapper.countColumn(columnName) == 0) {
            addColumn.run();
        }
    }

    private void ensureChunkColumn(String columnName, Runnable addColumn) {
        if (chunkMapper.countColumn(columnName) == 0) {
            addColumn.run();
        }
    }
}
