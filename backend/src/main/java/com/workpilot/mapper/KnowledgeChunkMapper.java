package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeChunk;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface KnowledgeChunkMapper {
    @Update("""
            CREATE TABLE IF NOT EXISTS knowledge_chunks (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              document_id BIGINT NOT NULL,
              document_version_id BIGINT,
              chunk_index INT NOT NULL,
              chunk_type VARCHAR(32) NOT NULL DEFAULT 'TEXT',
              section_title VARCHAR(255),
              heading_path VARCHAR(512),
              source_block_type VARCHAR(32),
              source_metadata_json TEXT,
              content TEXT NOT NULL,
              char_count INT NOT NULL,
              start_offset INT,
              end_offset INT,
              prev_chunk_index INT,
              next_chunk_index INT,
              embedding_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
              vector_id VARCHAR(128),
              indexed_at TIMESTAMP NULL,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_knowledge_chunks_document_id (document_id),
              INDEX idx_knowledge_chunks_document_version_id (document_version_id)
            )
            """)
    void ensureTable();

    @Select("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'knowledge_chunks'
              AND column_name = #{columnName}
            """)
    int countColumn(@Param("columnName") String columnName);

    /** 查询 knowledge_chunks 表中指定索引是否存在。 */
    @Select("""
            SELECT COUNT(*)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'knowledge_chunks'
              AND index_name = #{indexName}
            """)
    int countIndex(@Param("indexName") String indexName);

    /** 为 document_version_id 补充查询索引。 */
    @Update("ALTER TABLE knowledge_chunks ADD INDEX idx_knowledge_chunks_document_version_id (document_version_id)")
    void addDocumentVersionIdIndex();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN embedding_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' AFTER char_count")
    void addEmbeddingStatusColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN document_version_id BIGINT AFTER document_id")
    void addDocumentVersionIdColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN chunk_type VARCHAR(32) NOT NULL DEFAULT 'TEXT' AFTER chunk_index")
    void addChunkTypeColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN section_title VARCHAR(255) AFTER chunk_type")
    void addSectionTitleColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN heading_path VARCHAR(512) AFTER section_title")
    void addHeadingPathColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN source_block_type VARCHAR(32) AFTER heading_path")
    void addSourceBlockTypeColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN source_metadata_json TEXT AFTER source_block_type")
    void addSourceMetadataJsonColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN start_offset INT AFTER char_count")
    void addStartOffsetColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN end_offset INT AFTER start_offset")
    void addEndOffsetColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN prev_chunk_index INT AFTER end_offset")
    void addPrevChunkIndexColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN next_chunk_index INT AFTER prev_chunk_index")
    void addNextChunkIndexColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN vector_id VARCHAR(128) AFTER embedding_status")
    void addVectorIdColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN indexed_at TIMESTAMP NULL AFTER vector_id")
    void addIndexedAtColumn();

    @Insert("""
            INSERT INTO knowledge_chunks(
                document_id, document_version_id, chunk_index, chunk_type, section_title, heading_path, source_block_type, source_metadata_json, content, char_count,
                start_offset, end_offset, prev_chunk_index, next_chunk_index,
                embedding_status, vector_id, indexed_at
            )
            VALUES(
                #{documentId}, #{documentVersionId}, #{chunkIndex}, #{chunkType}, #{sectionTitle}, #{headingPath}, #{sourceBlockType}, #{sourceMetadataJson}, #{content}, #{charCount},
                #{startOffset}, #{endOffset}, #{prevChunkIndex}, #{nextChunkIndex},
                #{embeddingStatus}, #{vectorId}, #{indexedAt}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeChunk chunk);

    @Delete("DELETE FROM knowledge_chunks WHERE document_id = #{documentId}")
    void deleteByDocumentId(Long documentId);

    @Delete("DELETE FROM knowledge_chunks WHERE document_version_id = #{documentVersionId}")
    void deleteByDocumentVersionId(Long documentVersionId);

    @Select("""
            SELECT id, document_id, document_version_id, chunk_index, chunk_type, section_title, heading_path, source_block_type, source_metadata_json, content, char_count,
                   start_offset, end_offset, prev_chunk_index, next_chunk_index,
                   embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_id = #{documentId}
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findByDocumentId(Long documentId);

    @Select("""
            SELECT id, document_id, document_version_id, chunk_index, chunk_type, section_title, heading_path, source_block_type, source_metadata_json, content, char_count,
                   start_offset, end_offset, prev_chunk_index, next_chunk_index,
                   embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_version_id = #{documentVersionId}
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findByDocumentVersionId(Long documentVersionId);

    @Select("""
            SELECT id, document_id, document_version_id, chunk_index, chunk_type, section_title, heading_path, source_block_type, source_metadata_json, content, char_count,
                   start_offset, end_offset, prev_chunk_index, next_chunk_index,
                   embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_id = #{documentId}
              AND embedding_status = 'PENDING'
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findPendingByDocumentId(Long documentId);

    @Select("""
            SELECT id, document_id, document_version_id, chunk_index, chunk_type, section_title, heading_path, source_block_type, source_metadata_json, content, char_count,
                   start_offset, end_offset, prev_chunk_index, next_chunk_index,
                   embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_version_id = #{documentVersionId}
              AND embedding_status = 'PENDING'
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findPendingByDocumentVersionId(Long documentVersionId);

    @Update("""
            UPDATE knowledge_chunks
            SET embedding_status = 'INDEXED',
                vector_id = #{vectorId},
                indexed_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
            """)
    int markIndexed(@Param("id") Long id, @Param("vectorId") String vectorId);
}
