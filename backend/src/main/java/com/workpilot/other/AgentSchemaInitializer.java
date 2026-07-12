package com.workpilot.other;

import com.workpilot.mapper.AgentConversationMapper;
import com.workpilot.mapper.AgentRunAttachmentMapper;
import com.workpilot.mapper.AgentRunMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class AgentSchemaInitializer implements ApplicationRunner {
    private final AgentConversationMapper conversationMapper;
    private final AgentRunMapper agentRunMapper;
    private final AgentRunAttachmentMapper agentRunAttachmentMapper;

    public AgentSchemaInitializer(
            AgentConversationMapper conversationMapper,
            AgentRunMapper agentRunMapper,
            AgentRunAttachmentMapper agentRunAttachmentMapper
    ) {
        this.conversationMapper = conversationMapper;
        this.agentRunMapper = agentRunMapper;
        this.agentRunAttachmentMapper = agentRunAttachmentMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        conversationMapper.ensureTable();
        ensureAgentRunAttachmentTables();
        ensureAgentConversationRunLockColumns();
        ensureAgentRunAsyncColumns();
    }

    /** 创建 Agent 附件持久化相关表，供聊天附件历史查看和后续入库使用。 */
    private void ensureAgentRunAttachmentTables() {
        agentRunAttachmentMapper.ensureAttachmentTable();
        agentRunAttachmentMapper.ensureSegmentTable();
        agentRunAttachmentMapper.ensureKnowledgeImportTable();
    }

    /** 为旧 agent_conversations 表补齐 Agent 运行锁相关字段。 */
    private void ensureAgentConversationRunLockColumns() {
        if (conversationMapper.countColumn("running") == 0) {
            conversationMapper.addRunningColumn();
        }
        if (conversationMapper.countColumn("run_lock_token") == 0) {
            conversationMapper.addRunLockTokenColumn();
        }
        if (conversationMapper.countColumn("run_lock_expires_at") == 0) {
            conversationMapper.addRunLockExpiresAtColumn();
        }
        if (conversationMapper.countColumn("running_started_at") == 0) {
            conversationMapper.addRunningStartedAtColumn();
        }
    }

    /** 为旧 agent_runs 表补齐异步 Agent 任务和 SSE 结果相关字段。 */
    private void ensureAgentRunAsyncColumns() {
        if (agentRunMapper.countColumn("owner_username") == 0) {
            agentRunMapper.addOwnerUsernameColumn();
        }
        if (agentRunMapper.countColumn("steps_json") == 0) {
            agentRunMapper.addStepsJsonColumn();
        }
        if (agentRunMapper.countColumn("citations_json") == 0) {
            agentRunMapper.addCitationsJsonColumn();
        }
        if (agentRunMapper.countColumn("attachments_json") == 0) {
            agentRunMapper.addAttachmentsJsonColumn();
        }
        if (agentRunMapper.countColumn("ticket_suggested") == 0) {
            agentRunMapper.addTicketSuggestedColumn();
        }
        if (agentRunMapper.countColumn("error_message") == 0) {
            agentRunMapper.addErrorMessageColumn();
        }
        if (agentRunMapper.countColumn("sse_token") == 0) {
            agentRunMapper.addSseTokenColumn();
        }
        if (agentRunMapper.countColumn("sse_token_expires_at") == 0) {
            agentRunMapper.addSseTokenExpiresAtColumn();
        }
        if (agentRunMapper.countColumn("started_at") == 0) {
            agentRunMapper.addStartedAtColumn();
        }
        if (agentRunMapper.countColumn("finished_at") == 0) {
            agentRunMapper.addFinishedAtColumn();
        }
        if (agentRunMapper.countColumn("updated_at") == 0) {
            agentRunMapper.addUpdatedAtColumn();
        }
    }
}
