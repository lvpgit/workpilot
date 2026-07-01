package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface KnowledgeDocumentVersionMapper {
    /** 创建知识文档版本表。 */
    @Update("""
            CREATE TABLE IF NOT EXISTS knowledge_document_versions (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              document_id BIGINT NOT NULL,
              version_no INT NOT NULL,
              content_type VARCHAR(32) NOT NULL,
              status VARCHAR(32) NOT NULL,
              object_key VARCHAR(512),
              file_name VARCHAR(255),
              file_size BIGINT,
              content_text LONGTEXT,
              parsed_blocks_json LONGTEXT,
              index_error TEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              indexed_at TIMESTAMP NULL,
              UNIQUE KEY uk_knowledge_document_versions_doc_version (document_id, version_no),
              INDEX idx_knowledge_document_versions_document_id (document_id),
              INDEX idx_knowledge_document_versions_status (status)
            )
            """)
    void ensureTable();
    /** 查询 knowledge_document_versions 表中指定列是否存在。 */
    @Select("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'knowledge_document_versions'
              AND column_name = #{columnName}
            """)
    int countColumn(@Param("columnName") String columnName);

    /** 为知识文档版本表补充结构化解析块 JSON 字段。 */
    @Update("ALTER TABLE knowledge_document_versions ADD COLUMN parsed_blocks_json LONGTEXT AFTER content_text")
    void addParsedBlocksJsonColumn();

    /** 新增一个知识文档版本记录。 */
    @Insert("""
            INSERT INTO knowledge_document_versions(
                document_id, version_no, content_type, status, object_key, file_name, file_size, content_text, parsed_blocks_json, index_error, indexed_at
            )
            VALUES(
                #{documentId}, #{versionNo}, #{contentType}, #{status}, #{objectKey}, #{fileName}, #{fileSize}, #{contentText}, #{parsedBlocksJson}, #{indexError}, #{indexedAt}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeDocumentVersion version);

    /** 根据版本 ID 查询知识文档版本。 */
    @Select("""
            SELECT id, document_id, version_no, content_type, status, object_key, file_name, file_size,
                   content_text, parsed_blocks_json, index_error, created_at, indexed_at
            FROM knowledge_document_versions
            WHERE id = #{id}
            """)
    KnowledgeDocumentVersion findById(@Param("id") Long id);

    /** 查询一个知识文档下的所有版本，按版本号倒序返回。 */
    @Select("""
            SELECT id, document_id, version_no, content_type, status, object_key, file_name, file_size,
                   NULL AS content_text, NULL AS parsed_blocks_json, index_error, created_at, indexed_at
            FROM knowledge_document_versions
            WHERE document_id = #{documentId}
            ORDER BY version_no DESC
            """)
    List<KnowledgeDocumentVersion> findByDocumentId(@Param("documentId") Long documentId);

    /** 查询指定知识文档当前最大版本号。 */
    @Select("""
            SELECT COALESCE(MAX(version_no), 0)
            FROM knowledge_document_versions
            WHERE document_id = #{documentId}
            """)
    int findMaxVersionNo(@Param("documentId") Long documentId);

    /** 更新知识文档版本状态，并清空上一次索引错误。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = #{status},
                index_error = NULL
            WHERE id = #{id}
            """)
    int updateStatus(@Param("id") Long id, @Param("status") String status);

    /** 标记知识文档版本索引完成。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = 'INDEXED',
                index_error = NULL,
                indexed_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
            """)
    int markIndexed(@Param("id") Long id);

    /** 标记知识文档版本索引失败，并记录失败原因。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = 'INDEX_FAILED',
                index_error = #{indexError}
            WHERE id = #{id}
            """)
    int markIndexFailed(@Param("id") Long id, @Param("indexError") String indexError);

    /** 将同一文档下除当前激活版本外的其他版本归档。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = 'ARCHIVED'
            WHERE document_id = #{documentId}
              AND id <> #{activeVersionId}
              AND status <> 'DELETED'
            """)
    int archiveOtherVersions(
            @Param("documentId") Long documentId,
            @Param("activeVersionId") Long activeVersionId
    );

    /** 将知识文档版本标记为已删除，保留历史记录但不再允许激活。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = 'DELETED'
            WHERE id = #{id}
            """)
    int markDeleted(@Param("id") Long id);

    /** 将指定知识文档下的所有版本标记为已删除。 */
    @Update("""
            UPDATE knowledge_document_versions
            SET status = 'DELETED'
            WHERE document_id = #{documentId}
            """)
    int markDocumentVersionsDeleted(@Param("documentId") Long documentId);
    /** 物理删除指定知识文档版本记录。 */
    @Delete("DELETE FROM knowledge_document_versions WHERE id = #{id}")
    int deleteById(@Param("id") Long id);

    /** 物理删除指定知识文档下的全部版本记录。 */
    @Delete("DELETE FROM knowledge_document_versions WHERE document_id = #{documentId}")
    int deleteByDocumentId(@Param("documentId") Long documentId);
}
