package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentAttachmentSegment;
import com.workpilot.pojo.entity.AgentAttachmentKnowledgeImport;
import com.workpilot.pojo.entity.AgentRunAttachment;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AgentRunAttachmentMapper {
    /** 创建 Agent run 附件资源表，用于保存原始附件和派生附件元数据。 */
    @Update("""
            CREATE TABLE IF NOT EXISTS agent_run_attachments (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              run_id BIGINT NOT NULL,
              conversation_id VARCHAR(64) NOT NULL,
              owner_username VARCHAR(64) NOT NULL,
              parent_attachment_id BIGINT NULL,
              source_type VARCHAR(32) NOT NULL DEFAULT 'ORIGINAL',
              source VARCHAR(64),
              file_name VARCHAR(512) NOT NULL,
              content_type VARCHAR(128) NOT NULL,
              modality VARCHAR(32) NOT NULL,
              object_key VARCHAR(1024) NOT NULL,
              file_size BIGINT NOT NULL DEFAULT 0,
              status VARCHAR(32) NOT NULL DEFAULT 'READY',
              error_message TEXT,
              source_index INT,
              timestamp_seconds DOUBLE,
              page_number INT,
              metadata_json TEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_agent_run_attachments_run_id (run_id),
              INDEX idx_agent_run_attachments_conversation_id (conversation_id),
              INDEX idx_agent_run_attachments_owner (owner_username),
              INDEX idx_agent_run_attachments_parent (parent_attachment_id),
              INDEX idx_agent_run_attachments_object_key (object_key(255))
            )
            """)
    void ensureAttachmentTable();

    /** 创建 Agent 附件文本片段表，用于保存 OCR、ASR、文档解析文本等处理结果。 */
    @Update("""
            CREATE TABLE IF NOT EXISTS agent_attachment_segments (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              attachment_id BIGINT NOT NULL,
              run_id BIGINT NOT NULL,
              conversation_id VARCHAR(64) NOT NULL,
              owner_username VARCHAR(64) NOT NULL,
              segment_type VARCHAR(64) NOT NULL,
              title VARCHAR(512),
              content MEDIUMTEXT NOT NULL,
              char_count INT NOT NULL DEFAULT 0,
              sort_order INT NOT NULL DEFAULT 0,
              page_number INT,
              timestamp_start_seconds DOUBLE,
              timestamp_end_seconds DOUBLE,
              confidence DOUBLE,
              metadata_json TEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_agent_attachment_segments_attachment_id (attachment_id),
              INDEX idx_agent_attachment_segments_run_id (run_id),
              INDEX idx_agent_attachment_segments_conversation_id (conversation_id),
              INDEX idx_agent_attachment_segments_owner (owner_username),
              FULLTEXT INDEX ft_agent_attachment_segments_content (content)
            )
            """)
    void ensureSegmentTable();

    /** 创建 Agent 附件入库关系表，用于记录附件片段导入到知识文档和版本的结果。 */
    @Update("""
            CREATE TABLE IF NOT EXISTS agent_attachment_knowledge_imports (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              run_id BIGINT NOT NULL,
              conversation_id VARCHAR(64) NOT NULL,
              owner_username VARCHAR(64) NOT NULL,
              attachment_id BIGINT NOT NULL,
              segment_id BIGINT NOT NULL,
              knowledge_document_id BIGINT NOT NULL,
              knowledge_document_version_id BIGINT,
              import_mode VARCHAR(32) NOT NULL,
              import_scope VARCHAR(32) NOT NULL,
              created_by VARCHAR(64) NOT NULL,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_agent_attachment_imports_run_id (run_id),
              INDEX idx_agent_attachment_imports_attachment_id (attachment_id),
              INDEX idx_agent_attachment_imports_segment_id (segment_id),
              INDEX idx_agent_attachment_imports_document_id (knowledge_document_id),
              INDEX idx_agent_attachment_imports_owner (owner_username)
            )
            """)
    void ensureKnowledgeImportTable();

    /** 插入单个 Agent run 附件资源，并回填自增 ID。 */
    @Insert("""
            INSERT INTO agent_run_attachments(
                run_id, conversation_id, owner_username, parent_attachment_id,
                source_type, source, file_name, content_type, modality, object_key,
                file_size, status, error_message, source_index, timestamp_seconds,
                page_number, metadata_json
            )
            VALUES(
                #{runId}, #{conversationId}, #{ownerUsername}, #{parentAttachmentId},
                #{sourceType}, #{source}, #{fileName}, #{contentType}, #{modality}, #{objectKey},
                #{fileSize}, #{status}, #{errorMessage}, #{sourceIndex}, #{timestampSeconds},
                #{pageNumber}, #{metadataJson}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertAttachment(AgentRunAttachment attachment);

    /** 插入单个 Agent 附件文本片段，并回填自增 ID。 */
    @Insert("""
            INSERT INTO agent_attachment_segments(
                attachment_id, run_id, conversation_id, owner_username,
                segment_type, title, content, char_count, sort_order,
                page_number, timestamp_start_seconds, timestamp_end_seconds,
                confidence, metadata_json
            )
            VALUES(
                #{attachmentId}, #{runId}, #{conversationId}, #{ownerUsername},
                #{segmentType}, #{title}, #{content}, #{charCount}, #{sortOrder},
                #{pageNumber}, #{timestampStartSeconds}, #{timestampEndSeconds},
                #{confidence}, #{metadataJson}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertSegment(AgentAttachmentSegment segment);

    /** 插入单条 Agent 附件入库关系记录，并回填自增 ID。 */
    @Insert("""
            INSERT INTO agent_attachment_knowledge_imports(
                run_id, conversation_id, owner_username, attachment_id, segment_id,
                knowledge_document_id, knowledge_document_version_id,
                import_mode, import_scope, created_by
            )
            VALUES(
                #{runId}, #{conversationId}, #{ownerUsername}, #{attachmentId}, #{segmentId},
                #{knowledgeDocumentId}, #{knowledgeDocumentVersionId},
                #{importMode}, #{importScope}, #{createdBy}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertKnowledgeImport(AgentAttachmentKnowledgeImport knowledgeImport);

    /** 查询当前用户拥有的指定 run 下全部附件资源。 */
    @Select("""
            SELECT id, run_id, conversation_id, owner_username, parent_attachment_id,
                   source_type, source, file_name, content_type, modality, object_key,
                   file_size, status, error_message, source_index, timestamp_seconds,
                   page_number, metadata_json, created_at
            FROM agent_run_attachments
            WHERE run_id = #{runId}
              AND owner_username = #{ownerUsername}
            ORDER BY COALESCE(parent_attachment_id, id), source_type, source_index, id
            """)
    List<AgentRunAttachment> listAttachmentsByRun(
            @Param("runId") Long runId,
            @Param("ownerUsername") String ownerUsername
    );

    /** 查询当前用户拥有的指定 run 下全部附件文本片段。 */
    @Select("""
            SELECT id, attachment_id, run_id, conversation_id, owner_username,
                   segment_type, title, content, char_count, sort_order,
                   page_number, timestamp_start_seconds, timestamp_end_seconds,
                   confidence, metadata_json, created_at
            FROM agent_attachment_segments
            WHERE run_id = #{runId}
              AND owner_username = #{ownerUsername}
            ORDER BY attachment_id, sort_order, id
            """)
    List<AgentAttachmentSegment> listSegmentsByRun(
            @Param("runId") Long runId,
            @Param("ownerUsername") String ownerUsername
    );

    /** 查询当前用户拥有的指定 run 下全部附件入库关系记录。 */
    @Select("""
            SELECT id, run_id, conversation_id, owner_username, attachment_id, segment_id,
                   knowledge_document_id, knowledge_document_version_id,
                   import_mode, import_scope, created_by, created_at
            FROM agent_attachment_knowledge_imports
            WHERE run_id = #{runId}
              AND owner_username = #{ownerUsername}
            ORDER BY created_at, id
            """)
    List<AgentAttachmentKnowledgeImport> listKnowledgeImportsByRun(
            @Param("runId") Long runId,
            @Param("ownerUsername") String ownerUsername
    );

    /** 统计当前用户指定 run 下已有导入关系的附件文本片段数量。 */
    @Select("""
            <script>
            SELECT COUNT(DISTINCT segment_id)
            FROM agent_attachment_knowledge_imports
            WHERE run_id = #{runId}
              AND owner_username = #{ownerUsername}
              AND segment_id IN
              <foreach collection="segmentIds" item="segmentId" open="(" separator="," close=")">
                #{segmentId}
              </foreach>
            </script>
            """)
    int countImportedSegments(
            @Param("runId") Long runId,
            @Param("ownerUsername") String ownerUsername,
            @Param("segmentIds") List<Long> segmentIds
    );

    /** 查询当前用户拥有的指定附件下全部文本片段。 */
    @Select("""
            SELECT id, attachment_id, run_id, conversation_id, owner_username,
                   segment_type, title, content, char_count, sort_order,
                   page_number, timestamp_start_seconds, timestamp_end_seconds,
                   confidence, metadata_json, created_at
            FROM agent_attachment_segments
            WHERE attachment_id = #{attachmentId}
              AND owner_username = #{ownerUsername}
            ORDER BY sort_order, id
            """)
    List<AgentAttachmentSegment> listSegmentsByAttachment(
            @Param("attachmentId") Long attachmentId,
            @Param("ownerUsername") String ownerUsername
    );

    /** 查询当前用户拥有的指定 run 下单个附件资源。 */
    @Select("""
            SELECT id, run_id, conversation_id, owner_username, parent_attachment_id,
                   source_type, source, file_name, content_type, modality, object_key,
                   file_size, status, error_message, source_index, timestamp_seconds,
                   page_number, metadata_json, created_at
            FROM agent_run_attachments
            WHERE id = #{attachmentId}
              AND run_id = #{runId}
              AND owner_username = #{ownerUsername}
            """)
    AgentRunAttachment findAttachmentByIdForRunOwner(
            @Param("runId") Long runId,
            @Param("attachmentId") Long attachmentId,
            @Param("ownerUsername") String ownerUsername
    );

    /** 查询当前用户拥有的指定 run 下单个附件文本片段。 */
    @Select("""
            SELECT id, attachment_id, run_id, conversation_id, owner_username,
                   segment_type, title, content, char_count, sort_order,
                   page_number, timestamp_start_seconds, timestamp_end_seconds,
                   confidence, metadata_json, created_at
            FROM agent_attachment_segments
            WHERE id = #{segmentId}
              AND run_id = #{runId}
              AND owner_username = #{ownerUsername}
            """)
    AgentAttachmentSegment findSegmentByIdForRunOwner(
            @Param("runId") Long runId,
            @Param("segmentId") Long segmentId,
            @Param("ownerUsername") String ownerUsername
    );
}
