package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentRun;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AgentRunMapper {
    @Select("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'agent_runs'
              AND column_name = #{columnName}
            """)
    int countColumn(@Param("columnName") String columnName);

    @Update("ALTER TABLE agent_runs ADD COLUMN owner_username VARCHAR(64) AFTER conversation_id")
    void addOwnerUsernameColumn();

    @Insert("""
            INSERT INTO agent_runs(conversation_id, owner_username, user_message, final_answer, status)
            VALUES(#{conversationId}, #{ownerUsername}, #{userMessage}, #{finalAnswer}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AgentRun param);
}
