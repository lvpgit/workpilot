package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeDocument;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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

    @Update("""
            ALTER TABLE knowledge_documents
              ADD COLUMN  object_key VARCHAR(512) AFTER status,
              ADD COLUMN  file_name VARCHAR(255) AFTER object_key,
              ADD COLUMN  file_size BIGINT AFTER file_name,
              ADD COLUMN  content_text LONGTEXT AFTER file_size
            """)
    void ensureUploadColumns();

    @Select("""
            SELECT id, title, category, content_type, status, object_key, file_name, file_size, created_at
            FROM knowledge_documents
            ORDER BY id DESC
            """)
    List<KnowledgeDocument> findAll();

    @Insert("""
            INSERT INTO knowledge_documents(title, category, content_type, status, object_key, file_name, file_size, content_text)
            VALUES(#{title}, #{category}, #{contentType}, #{status}, #{objectKey}, #{fileName}, #{fileSize}, #{contentText})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeDocument param);
}
