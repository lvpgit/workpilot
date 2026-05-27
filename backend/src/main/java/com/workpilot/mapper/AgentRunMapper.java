package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentRun;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;

@Mapper
public interface AgentRunMapper {
    @Insert("""
            INSERT INTO agent_runs(conversation_id, user_message, final_answer, status)
            VALUES(#{conversationId}, #{userMessage}, #{finalAnswer}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(AgentRun param);
}
