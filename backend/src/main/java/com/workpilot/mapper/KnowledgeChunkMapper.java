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
              chunk_index INT NOT NULL,
              content TEXT NOT NULL,
              char_count INT NOT NULL,
              embedding_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
              vector_id VARCHAR(128),
              indexed_at TIMESTAMP NULL,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_knowledge_chunks_document_id (document_id)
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

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN embedding_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' AFTER char_count")
    void addEmbeddingStatusColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN vector_id VARCHAR(128) AFTER embedding_status")
    void addVectorIdColumn();

    @Update("ALTER TABLE knowledge_chunks ADD COLUMN indexed_at TIMESTAMP NULL AFTER vector_id")
    void addIndexedAtColumn();

    @Insert("""
            INSERT INTO knowledge_chunks(document_id, chunk_index, content, char_count, embedding_status, vector_id, indexed_at)
            VALUES(#{documentId}, #{chunkIndex}, #{content}, #{charCount}, #{embeddingStatus}, #{vectorId}, #{indexedAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeChunk chunk);

    @Delete("DELETE FROM knowledge_chunks WHERE document_id = #{documentId}")
    void deleteByDocumentId(Long documentId);

    @Select("""
            SELECT id, document_id, chunk_index, content, char_count, embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_id = #{documentId}
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findByDocumentId(Long documentId);

    @Select("""
            SELECT id, document_id, chunk_index, content, char_count, embedding_status, vector_id, indexed_at, created_at
            FROM knowledge_chunks
            WHERE document_id = #{documentId}
              AND embedding_status = 'PENDING'
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findPendingByDocumentId(Long documentId);

    @Update("""
            UPDATE knowledge_chunks
            SET embedding_status = 'INDEXED',
                vector_id = #{vectorId},
                indexed_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
            """)
    int markIndexed(@Param("id") Long id, @Param("vectorId") String vectorId);
}
