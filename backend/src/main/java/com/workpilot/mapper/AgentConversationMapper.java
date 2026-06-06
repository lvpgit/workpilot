package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentConversation;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AgentConversationMapper {
    @Update("""
            CREATE TABLE IF NOT EXISTS agent_conversations (
              id BIGINT PRIMARY KEY AUTO_INCREMENT,
              conversation_id VARCHAR(64) NOT NULL,
              owner_username VARCHAR(64) NOT NULL,
              title VARCHAR(255),
              status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
              last_active_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              deleted_at TIMESTAMP NULL,
              running TINYINT(1) NOT NULL DEFAULT 0,
              run_lock_token VARCHAR(64) NULL,
              run_lock_expires_at TIMESTAMP NULL,
              running_started_at TIMESTAMP NULL,
              UNIQUE KEY uk_agent_conversations_conversation_id (conversation_id),
              INDEX idx_agent_conversations_owner_status (owner_username, status),
              INDEX idx_agent_conversations_last_active_at (last_active_at)
            )
            """)
    void ensureTable();

    /** 查询 agent_conversations 是否已经存在指定列，用于启动时兼容旧数据库结构。 */
    @Select("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'agent_conversations'
              AND column_name = #{columnName}
            """)
    int countColumn(@Param("columnName") String columnName);

    /** 为旧 agent_conversations 表补充运行中标记字段。 */
    @Update("ALTER TABLE agent_conversations ADD COLUMN running TINYINT(1) NOT NULL DEFAULT 0 AFTER deleted_at")
    void addRunningColumn();

    /** 为旧 agent_conversations 表补充运行锁 token 字段。 */
    @Update("ALTER TABLE agent_conversations ADD COLUMN run_lock_token VARCHAR(64) NULL AFTER running")
    void addRunLockTokenColumn();

    /** 为旧 agent_conversations 表补充运行锁过期时间字段。 */
    @Update("ALTER TABLE agent_conversations ADD COLUMN run_lock_expires_at TIMESTAMP NULL AFTER run_lock_token")
    void addRunLockExpiresAtColumn();

    /** 为旧 agent_conversations 表补充运行开始时间字段。 */
    @Update("ALTER TABLE agent_conversations ADD COLUMN running_started_at TIMESTAMP NULL AFTER run_lock_expires_at")
    void addRunningStartedAtColumn();

    @Insert("""
            INSERT INTO agent_conversations(conversation_id, owner_username, title, status)
            VALUES(#{conversationId}, #{ownerUsername}, #{title}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AgentConversation param);

    @Select("""
            SELECT id, conversation_id, owner_username, title, status,
                   created_at, updated_at, last_active_at, deleted_at,
                   running, run_lock_token, run_lock_expires_at, running_started_at
            FROM agent_conversations
            WHERE conversation_id = #{conversationId}
            """)
    AgentConversation findByConversationId(String conversationId);

    @Select("""
            SELECT id, conversation_id, owner_username, title, status,
                   created_at, updated_at, last_active_at, deleted_at,
                   running, run_lock_token, run_lock_expires_at, running_started_at
            FROM agent_conversations
            WHERE owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
            ORDER BY last_active_at DESC, id DESC
            """)
    List<AgentConversation> findActiveByOwner(String ownerUsername);

    @Update("""
            UPDATE agent_conversations
            SET last_active_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
            """)
    int touchActive(@Param("conversationId") String conversationId, @Param("ownerUsername") String ownerUsername);

    /** 首次运行 Agent 时填充会话标题；已有标题时不会覆盖用户已经看到的标题。 */
    @Update("""
            UPDATE agent_conversations
            SET title = #{title},
                updated_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
              AND (title IS NULL OR title = '')
            """)
    int fillTitleIfBlank(
            @Param("conversationId") String conversationId,
            @Param("ownerUsername") String ownerUsername,
            @Param("title") String title
    );

    @Update("""
            UPDATE agent_conversations
            SET status = 'DELETED',
                deleted_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
            """)
    int markDeleted(@Param("conversationId") String conversationId, @Param("ownerUsername") String ownerUsername);

    /** 原子抢占当前会话的 Agent 运行锁；返回 1 表示抢锁成功，返回 0 表示会话不存在或锁仍被占用。 */
    @Update("""
            UPDATE agent_conversations
            SET running = 1,
                run_lock_token = #{lockToken},
                run_lock_expires_at = #{expiresAt},
                running_started_at = CURRENT_TIMESTAMP,
                updated_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
              AND (
                    running = 0
                    OR run_lock_expires_at IS NULL
                    OR run_lock_expires_at < CURRENT_TIMESTAMP
                  )
            """)
    int acquireRunLock(
            @Param("conversationId") String conversationId,
            @Param("ownerUsername") String ownerUsername,
            @Param("lockToken") String lockToken,
            @Param("expiresAt") LocalDateTime expiresAt
    );

    /** 释放当前请求持有的 Agent 运行锁；token 不匹配时不会误释放其他请求的锁。 */
    @Update("""
            UPDATE agent_conversations
            SET running = 0,
                run_lock_token = NULL,
                run_lock_expires_at = NULL,
                running_started_at = NULL,
                updated_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND run_lock_token = #{lockToken}
            """)
    int releaseRunLock(
            @Param("conversationId") String conversationId,
            @Param("ownerUsername") String ownerUsername,
            @Param("lockToken") String lockToken
    );
}
