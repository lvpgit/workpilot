package com.workpilot.mapper;

import com.workpilot.pojo.entity.AuditLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AuditLogMapper {
    @Update("""
            CREATE TABLE IF NOT EXISTS audit_logs (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              actor VARCHAR(64) NOT NULL,
              actor_display_name VARCHAR(128),
              action VARCHAR(64) NOT NULL,
              resource_type VARCHAR(64) NOT NULL,
              resource_id VARCHAR(64),
              description TEXT,
              actor_user_id BIGINT,
              source VARCHAR(16),
              run_id BIGINT,
              decision VARCHAR(16),
              result VARCHAR(24),
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              INDEX idx_audit_run (run_id, id)
            )
            """)
    void ensureTable();

    /** 按后端核实的用户编号 userId 查询操作时的姓名，缺失时返回 null。 */
    @Select("SELECT NULLIF(TRIM(display_name), '') FROM users WHERE id = #{userId}")
    String findActorDisplayName(@Param("userId") Long userId);

    @Insert("""
            INSERT INTO audit_logs(actor, actor_display_name, actor_user_id, source, run_id, decision, result,
                                   action, resource_type, resource_id, description)
            VALUES(#{actor}, #{actorDisplayName}, #{actorUserId}, #{source}, #{runId}, #{decision}, #{result},
                   #{action}, #{resourceType}, #{resourceId}, #{description})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AuditLog param);

    /** 按可选运行编号 runId 查询，返回最近 limit 条审计记录。 */
    @Select("""
            <script>
            SELECT id, actor, actor_display_name, actor_user_id, source, run_id, decision, result,
                   action, resource_type, resource_id, description, created_at
            FROM audit_logs
            <if test="runId != null">WHERE run_id = #{runId}</if>
            ORDER BY id DESC
            LIMIT #{limit}
            </script>
            """)
    List<AuditLog> findRecent(@Param("limit") int limit, @Param("runId") Long runId);
}
