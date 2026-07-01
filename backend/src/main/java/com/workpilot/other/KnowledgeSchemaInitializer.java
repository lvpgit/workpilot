package com.workpilot.other;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.mapper.KnowledgeDocumentVersionMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeSchemaInitializer implements ApplicationRunner {
    private final KnowledgeDocumentMapper documentMapper;
    private final KnowledgeDocumentVersionMapper versionMapper;
    private final KnowledgeChunkMapper chunkMapper;

    public KnowledgeSchemaInitializer(
            KnowledgeDocumentMapper documentMapper,
            KnowledgeDocumentVersionMapper versionMapper,
            KnowledgeChunkMapper chunkMapper
    ) {
        this.documentMapper = documentMapper;
        this.versionMapper = versionMapper;
        this.chunkMapper = chunkMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        documentMapper.ensureTable();
        ensureColumn("active_version_id", documentMapper::addActiveVersionIdColumn);
        ensureColumn("object_key", documentMapper::addObjectKeyColumn);
        ensureColumn("file_name", documentMapper::addFileNameColumn);
        ensureColumn("file_size", documentMapper::addFileSizeColumn);
        ensureColumn("content_text", documentMapper::addContentTextColumn);
        ensureColumn("updated_at", documentMapper::addUpdatedAtColumn);
        ensureColumn("deleted_at", documentMapper::addDeletedAtColumn);
        versionMapper.ensureTable();
        ensureVersionColumn("parsed_blocks_json", versionMapper::addParsedBlocksJsonColumn);
        chunkMapper.ensureTable();
        ensureChunkColumn("document_version_id", chunkMapper::addDocumentVersionIdColumn);
        ensureChunkIndex("idx_knowledge_chunks_document_version_id", chunkMapper::addDocumentVersionIdIndex);
        ensureChunkColumn("chunk_type", chunkMapper::addChunkTypeColumn);
        ensureChunkColumn("section_title", chunkMapper::addSectionTitleColumn);
        ensureChunkColumn("heading_path", chunkMapper::addHeadingPathColumn);
        ensureChunkColumn("source_block_type", chunkMapper::addSourceBlockTypeColumn);
        ensureChunkColumn("source_metadata_json", chunkMapper::addSourceMetadataJsonColumn);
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


    private void ensureVersionColumn(String columnName, Runnable addColumn) {
        if (versionMapper.countColumn(columnName) == 0) {
            addColumn.run();
        }
    }
    private void ensureChunkColumn(String columnName, Runnable addColumn) {
        if (chunkMapper.countColumn(columnName) == 0) {
            addColumn.run();
        }
    }

    private void ensureChunkIndex(String indexName, Runnable addIndex) {
        if (chunkMapper.countIndex(indexName) == 0) {
            addIndex.run();
        }
    }
}
