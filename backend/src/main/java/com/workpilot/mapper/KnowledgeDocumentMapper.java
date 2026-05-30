package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeDocument;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface KnowledgeDocumentMapper {
    @Update("""
            CREATE TABLE IF NOT EXISTS knowledge_documents (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              title VARCHAR(255) NOT NULL,
              category VARCHAR(64) NOT NULL,
              content_type VARCHAR(32) NOT NULL,
              status VARCHAR(32) NOT NULL,
              object_key VARCHAR(512),
              file_name VARCHAR(255),
              file_size BIGINT,
              content_text LONGTEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """)
    void ensureTable();

    @Select("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'knowledge_documents'
              AND column_name = #{columnName}
            """)
    int countColumn(@Param("columnName") String columnName);

    @Update("ALTER TABLE knowledge_documents ADD COLUMN object_key VARCHAR(512) AFTER status")
    void addObjectKeyColumn();

    @Update("ALTER TABLE knowledge_documents ADD COLUMN file_name VARCHAR(255) AFTER object_key")
    void addFileNameColumn();

    @Update("ALTER TABLE knowledge_documents ADD COLUMN file_size BIGINT AFTER file_name")
    void addFileSizeColumn();

    @Update("ALTER TABLE knowledge_documents ADD COLUMN content_text LONGTEXT AFTER file_size")
    void addContentTextColumn();

    @Select("""
            SELECT id, title, category, content_type, status, object_key, file_name, file_size, created_at
            FROM knowledge_documents
            ORDER BY id DESC
            """)
    List<KnowledgeDocument> findAll();

    @Select("""
            SELECT id, title, category, content_type, status, object_key, file_name, file_size, created_at
            FROM knowledge_documents
            WHERE id = #{id}
            """)
    KnowledgeDocument findById(@Param("id") Long id);

    @Select("""
            <script>
            SELECT id, title, category, content_type, status, object_key, file_name, file_size, created_at
            FROM knowledge_documents
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
              #{id}
            </foreach>
            </script>
            """)
    List<KnowledgeDocument> findByIds(@Param("ids") List<Long> ids);

    @Insert("""
            INSERT INTO knowledge_documents(title, category, content_type, status, object_key, file_name, file_size, content_text)
            VALUES(#{title}, #{category}, #{contentType}, #{status}, #{objectKey}, #{fileName}, #{fileSize}, #{contentText})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeDocument param);

    @Update("""
          UPDATE knowledge_documents
          SET status = #{status}
          WHERE id = #{id}
          """)
    int updateStatus(@Param("id") Long id, @Param("status") String status);
}
