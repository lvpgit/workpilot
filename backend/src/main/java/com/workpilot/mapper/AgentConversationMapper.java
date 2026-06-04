package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentConversation;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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
              UNIQUE KEY uk_agent_conversations_conversation_id (conversation_id),
              INDEX idx_agent_conversations_owner_status (owner_username, status),
              INDEX idx_agent_conversations_last_active_at (last_active_at)
            )
            """)
    void ensureTable();

    @Insert("""
            INSERT INTO agent_conversations(conversation_id, owner_username, title, status)
            VALUES(#{conversationId}, #{ownerUsername}, #{title}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AgentConversation param);

    @Select("""
            SELECT id, conversation_id, owner_username, title, status,
                   created_at, updated_at, last_active_at, deleted_at
            FROM agent_conversations
            WHERE conversation_id = #{conversationId}
            """)
    AgentConversation findByConversationId(String conversationId);

    @Select("""
            SELECT id, conversation_id, owner_username, title, status,
                   created_at, updated_at, last_active_at, deleted_at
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

    @Update("""
            UPDATE agent_conversations
            SET status = 'DELETED',
                deleted_at = CURRENT_TIMESTAMP
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'ACTIVE'
            """)
    int markDeleted(@Param("conversationId") String conversationId, @Param("ownerUsername") String ownerUsername);
}
