package com.workpilot.mapper;

import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.AuditActor;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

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

    /**
     * 为旧 agent_runs 表补充执行步骤 JSON 字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN steps_json TEXT AFTER final_answer")
    void addStepsJsonColumn();

    /**
     * 为旧 agent_runs 表补充引用来源 JSON 字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN citations_json TEXT AFTER steps_json")
    void addCitationsJsonColumn();

    /**
     * 为旧 agent_runs 表补充聊天附件元数据 JSON 字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN attachments_json TEXT AFTER citations_json")
    void addAttachmentsJsonColumn();

    /**
     * 为旧 agent_runs 表补充是否建议创建工单字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN ticket_suggested TINYINT(1) NOT NULL DEFAULT 0 AFTER attachments_json")
    void addTicketSuggestedColumn();

    /**
     * 为旧 agent_runs 表补充运行失败错误信息字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN error_message TEXT AFTER ticket_suggested")
    void addErrorMessageColumn();

    /**
     * 为旧 agent_runs 表补充 SSE 订阅 token 字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN sse_token VARCHAR(128) AFTER error_message")
    void addSseTokenColumn();

    /**
     * 为旧 agent_runs 表补充 SSE 订阅 token 过期时间字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN sse_token_expires_at TIMESTAMP NULL AFTER sse_token")
    void addSseTokenExpiresAtColumn();

    /**
     * 为旧 agent_runs 表补充任务开始时间字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN started_at TIMESTAMP NULL AFTER status")
    void addStartedAtColumn();

    /**
     * 为旧 agent_runs 表补充任务结束时间字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN finished_at TIMESTAMP NULL AFTER started_at")
    void addFinishedAtColumn();

    /**
     * 为旧 agent_runs 表补充更新时间字段。
     */
    @Update("ALTER TABLE agent_runs ADD COLUMN updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER finished_at")
    void addUpdatedAtColumn();

    /**
     * 工具只能代表正在执行的运行发起人，旧记录不按用户名猜测归属。
     * @param runId 由后端从委托凭据解析的运行 ID
     * @return 带运行编号的有效发起人，运行结束或账号停用时返回空
     */
    @Select("""
            SELECT u.id AS user_id, u.username, r.id AS run_id FROM agent_runs r
            JOIN users u ON u.id = r.owner_user_id AND u.enabled = 1
            WHERE r.id = #{runId} AND r.status = 'RUNNING'
            """)
    AuditActor findRunningActor(@Param("runId") Long runId);

    /**
     * 创建运行记录，异步任务为 PENDING，同步请求直接进入 RUNNING。
     * @param run 带发起人 ID 的运行数据
     * @return 无，主键回填到 run
     */
    @Insert("""
            INSERT INTO agent_runs(
                conversation_id, owner_username, owner_user_id, user_message, attachments_json, status,
                sse_token, sse_token_expires_at, started_at
            )
            VALUES(
                #{conversationId}, #{ownerUsername}, #{ownerUserId}, #{userMessage}, #{attachmentsJson}, #{status},
                #{sseToken}, #{sseTokenExpiresAt}, #{startedAt}
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insertPending(AgentRun param);

    /**
     * 查询当前用户拥有的指定 Agent 运行任务。
     */
    @Select("""
            SELECT id, conversation_id, owner_username, owner_user_id, user_message, final_answer,
                   steps_json, citations_json, attachments_json, ticket_suggested, error_message,
                   sse_token, sse_token_expires_at, status, resume_hash,
                   started_at, finished_at, updated_at, created_at
            FROM agent_runs
            WHERE id = #{id}
              AND owner_username = #{ownerUsername}
            """)
    AgentRun findOwnedById(@Param("id") Long id, @Param("ownerUsername") String ownerUsername);

    /**
     * 根据 runId 和短期 SSE token 查询运行任务，用于 EventSource 订阅鉴权。
     */
    @Select("""
            SELECT id, conversation_id, owner_username, user_message, final_answer,
                   steps_json, citations_json, attachments_json, ticket_suggested, error_message,
                   sse_token, sse_token_expires_at, status,
                   started_at, finished_at, updated_at, created_at
            FROM agent_runs
            WHERE id = #{id}
              AND sse_token = #{sseToken}
            """)
    AgentRun findBySseToken(@Param("id") Long id, @Param("sseToken") String sseToken);

    /**
     * 统计当前会话下仍在等待人工确认的 Agent run 数量。
     */
    @Select("""
            SELECT COUNT(*)
            FROM agent_runs
            WHERE conversation_id = #{conversationId}
              AND owner_username = #{ownerUsername}
              AND status = 'WAITING_FOR_HUMAN'
            """)
    int countWaitingForHuman(
            @Param("conversationId") String conversationId,
            @Param("ownerUsername") String ownerUsername
    );

    /**
     * 将当前用户拥有的 Agent 运行任务标记为 RUNNING。
     */
    @Update("""
            UPDATE agent_runs
            SET status = 'RUNNING',
                started_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
              AND owner_username = #{ownerUsername}
            """)
    int markRunning(@Param("id") Long id, @Param("ownerUsername") String ownerUsername);

    /**
     * 将当前用户拥有的 Agent 运行任务标记为 COMPLETED，并保存最终结果。
     */
    @Update("""
            UPDATE agent_runs
            SET status = 'COMPLETED',
                final_answer = #{finalAnswer},
                steps_json = #{stepsJson},
                citations_json = #{citationsJson},
                ticket_suggested = #{ticketSuggested},
                error_message = NULL,
                finished_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
              AND owner_username = #{ownerUsername}
            """)
    int markCompleted(
            @Param("id") Long id,
            @Param("ownerUsername") String ownerUsername,
            @Param("finalAnswer") String finalAnswer,
            @Param("stepsJson") String stepsJson,
            @Param("citationsJson") String citationsJson,
            @Param("ticketSuggested") boolean ticketSuggested
    );

    /**
     * 将当前用户拥有的 Agent 运行任务标记为 FAILED，并保存失败原因。
     */
    @Update("""
            UPDATE agent_runs
            SET status = 'FAILED',
                error_message = #{errorMessage},
                finished_at = CURRENT_TIMESTAMP
            WHERE id = #{id}
              AND owner_username = #{ownerUsername}
            """)
    int markFailed(
            @Param("id") Long id,
            @Param("ownerUsername") String ownerUsername,
            @Param("errorMessage") String errorMessage
    );

    /**
     * 将当前用户拥有的 Agent 运行任务标记为等待人工确认，并保留已产生的执行步骤。
     */
    @Update("""
            UPDATE agent_runs
            SET status = 'WAITING_FOR_HUMAN',
                steps_json = #{stepsJson},
                resume_hash = NULL,
                error_message = NULL
            WHERE id = #{id}
              AND owner_username = #{ownerUsername}
            """)
    int markWaitingForHuman(
            @Param("id") Long id,
            @Param("ownerUsername") String ownerUsername,
            @Param("stepsJson") String stepsJson
    );

    /**
     * 只允许一个请求接管刚才读取的待审批状态，同时换发订阅令牌。
     * @param run 归属已核对的旧运行快照
     * @param sseToken 新订阅令牌
     * @param expiresAt 新令牌到期时间
     * @param resumeHash 本次审批编号和决定摘要
     * @return 成功为 1，已有其他请求恢复或进入下一轮审批为 0
     */
    @Update("""
            UPDATE agent_runs
            SET status = 'RUNNING', started_at = CURRENT_TIMESTAMP,
                sse_token = #{sseToken}, sse_token_expires_at = #{expiresAt}, resume_hash = #{resumeHash}
            WHERE id = #{run.id} AND owner_user_id = #{run.ownerUserId}
              AND status = 'WAITING_FOR_HUMAN' AND sse_token <=> #{run.sseToken}
            """)
    int resumeWaiting(@Param("run") AgentRun run, @Param("sseToken") String sseToken,
                      @Param("expiresAt") LocalDateTime expiresAt, @Param("resumeHash") String resumeHash);

    @Select("""
            SELECT id, conversation_id, owner_username, user_message, final_answer,
                   steps_json, citations_json, attachments_json, ticket_suggested, error_message,
                   sse_token, sse_token_expires_at, status,
                   started_at, finished_at, updated_at, created_at
            FROM (
                SELECT id, conversation_id, owner_username, user_message, final_answer,
                       steps_json, citations_json, attachments_json, ticket_suggested, error_message,
                       sse_token, sse_token_expires_at, status,
                       started_at, finished_at, updated_at, created_at
                FROM agent_runs
                WHERE conversation_id = #{conversationId}
                  AND owner_username = #{ownerUsername}
                ORDER BY created_at DESC
                LIMIT #{limit}
            ) recent_runs
            ORDER BY created_at ASC
            """)
    List<AgentRun> listConversationRuns(@Param("conversationId") String conversationId, @Param("ownerUsername") String ownerUsername, @Param("limit") int limit);
}
