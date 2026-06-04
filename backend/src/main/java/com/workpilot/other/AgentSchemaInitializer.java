package com.workpilot.other;

import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.mapper.AgentRunMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class AgentSchemaInitializer implements ApplicationRunner {
    private final AgentConversationMapper conversationMapper;
    private final AgentRunMapper agentRunMapper;

    public AgentSchemaInitializer(AgentConversationMapper conversationMapper, AgentRunMapper agentRunMapper) {
        this.conversationMapper = conversationMapper;
        this.agentRunMapper = agentRunMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        conversationMapper.ensureTable();
        if (agentRunMapper.countColumn("owner_username") == 0) {
            agentRunMapper.addOwnerUsernameColumn();
        }
    }
}
