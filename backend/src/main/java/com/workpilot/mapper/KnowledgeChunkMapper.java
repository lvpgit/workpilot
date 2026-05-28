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
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_knowledge_chunks_document_id (document_id)
            )
            """)
    void ensureTable();

    @Insert("""
            INSERT INTO knowledge_chunks(document_id, chunk_index, content, char_count)
            VALUES(#{documentId}, #{chunkIndex}, #{content}, #{charCount})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeChunk chunk);

    @Delete("DELETE FROM knowledge_chunks WHERE document_id = #{documentId}")
    void deleteByDocumentId(Long documentId);

    @Select("""
            SELECT id, document_id, chunk_index, content, char_count, created_at
            FROM knowledge_chunks
            WHERE document_id = #{documentId}
            ORDER BY chunk_index ASC
            """)
    List<KnowledgeChunk> findByDocumentId(Long documentId);
}
