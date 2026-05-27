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
              action VARCHAR(64) NOT NULL,
              resource_type VARCHAR(64) NOT NULL,
              resource_id VARCHAR(64),
              description TEXT,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """)
    void ensureTable();

    @Insert("""
            INSERT INTO audit_logs(actor, action, resource_type, resource_id, description)
            VALUES(#{actor}, #{action}, #{resourceType}, #{resourceId}, #{description})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AuditLog param);

    @Select("""
            SELECT id, actor, action, resource_type, resource_id, description, created_at
            FROM audit_logs
            ORDER BY id DESC
            LIMIT #{limit}
            """)
    List<AuditLog> findRecent(@Param("limit") int limit);
}
