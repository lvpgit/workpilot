package com.workpilot.mapper;

import com.workpilot.pojo.entity.KnowledgeDocument;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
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
              active_version_id BIGINT,
              content_type VARCHAR(32) NOT NULL,
              status VARCHAR(32) NOT NULL,
              object_key VARCHAR(512),
              file_name VARCHAR(255),
              file_size BIGINT,
              content_text LONGTEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
              deleted_at TIMESTAMP NULL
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

    @Update("ALTER TABLE knowledge_documents ADD COLUMN active_version_id BIGINT AFTER category")
    void addActiveVersionIdColumn();

    @Update("ALTER TABLE knowledge_documents ADD COLUMN updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER created_at")
    void addUpdatedAtColumn();

    @Update("ALTER TABLE knowledge_documents ADD COLUMN deleted_at TIMESTAMP NULL AFTER updated_at")
    void addDeletedAtColumn();

    @Select("""
            SELECT id, title, category, active_version_id, content_type, status, object_key, file_name, file_size,
                   content_text, created_at, updated_at, deleted_at
            FROM knowledge_documents
            WHERE deleted_at IS NULL
            ORDER BY id DESC
            """)
    List<KnowledgeDocument> findAll();

    /** 查询已软删除的知识文档，供管理员执行物理清理。 */
    @Select("""
            SELECT id, title, category, active_version_id, content_type, status, object_key, file_name, file_size,
                   content_text, created_at, updated_at, deleted_at
            FROM knowledge_documents
            WHERE deleted_at IS NOT NULL
            ORDER BY deleted_at DESC, id DESC
            """)
    List<KnowledgeDocument> findDeleted();

    @Select("""
            SELECT id, title, category, active_version_id, content_type, status, object_key, file_name, file_size,
                   content_text, created_at, updated_at, deleted_at
            FROM knowledge_documents
            WHERE id = #{id}
            """)
    KnowledgeDocument findById(@Param("id") Long id);

    @Select("""
            <script>
            SELECT id, title, category, active_version_id, content_type, status, object_key, file_name, file_size,
                   content_text, created_at, updated_at, deleted_at
            FROM knowledge_documents
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
              #{id}
            </foreach>
            </script>
            """)
    List<KnowledgeDocument> findByIds(@Param("ids") List<Long> ids);

    @Insert("""
            INSERT INTO knowledge_documents(title, category, active_version_id, content_type, status, object_key, file_name, file_size, content_text)
            VALUES(#{title}, #{category}, #{activeVersionId}, #{contentType}, #{status}, #{objectKey}, #{fileName}, #{fileSize}, #{contentText})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(KnowledgeDocument param);

    @Update("""
          UPDATE knowledge_documents
          SET status = #{status}
          WHERE id = #{id}
          """)
    int updateStatus(@Param("id") Long id, @Param("status") String status);

    @Update("""
          UPDATE knowledge_documents
          SET active_version_id = #{activeVersionId},
              status = #{status}
          WHERE id = #{id}
          """)
    int activateVersion(
            @Param("id") Long id,
            @Param("activeVersionId") Long activeVersionId,
            @Param("status") String status
    );

    @Update("""
          UPDATE knowledge_documents
          SET content_type = #{contentType},
              object_key = #{objectKey},
              file_name = #{fileName},
              file_size = #{fileSize},
              content_text = #{contentText}
          WHERE id = #{id}
          """)
    int updateActiveFileSnapshot(
            @Param("id") Long id,
            @Param("contentType") String contentType,
            @Param("objectKey") String objectKey,
            @Param("fileName") String fileName,
            @Param("fileSize") Long fileSize,
            @Param("contentText") String contentText
    );

    @Update("""
          UPDATE knowledge_documents
          SET status = 'DELETED',
              deleted_at = CURRENT_TIMESTAMP
          WHERE id = #{id}
          """)
    int markDeleted(@Param("id") Long id);
    /** 物理删除知识文档主记录。 */
    @Delete("DELETE FROM knowledge_documents WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
