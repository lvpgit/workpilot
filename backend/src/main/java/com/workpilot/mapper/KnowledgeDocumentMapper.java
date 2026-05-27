package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeDocument;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface KnowledgeDocumentMapper {
    @Select("""
            SELECT id, title, category, content_type, status, created_at
            FROM knowledge_documents
            ORDER BY id DESC
            """)
    List<KnowledgeDocument> findAll();

    @Insert("""
            INSERT INTO knowledge_documents(title, category, content_type, status)
            VALUES(#{title}, #{category}, #{contentType}, 'DRAFT')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeDocument param);
}

