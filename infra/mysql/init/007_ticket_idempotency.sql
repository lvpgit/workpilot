-- 回执不重复保存标题、描述、审批内容或令牌。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_migrate_007_ticket_idempotency;
DELIMITER $$

-- 添加请求回执和审批重试标识。无入参、无返回值，重复执行不改变已有记录。
CREATE PROCEDURE wp_migrate_007_ticket_idempotency()
SQL SECURITY INVOKER
BEGIN
    IF NOT EXISTS (SELECT 1 FROM workpilot_schema_migrations WHERE version = '006_ticket_version') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请先执行工单版本迁移 006';
    END IF;

    CREATE TABLE IF NOT EXISTS ticket_write_requests (
        user_id BIGINT NOT NULL,
        channel VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'WEB 或 AGENT',
        request_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '网页请求号或审批号',
        request_hash CHAR(64) CHARACTER SET ascii NOT NULL COMMENT '操作、目标、参数及运行编号的摘要',
        ticket_id BIGINT NULL COMMENT '事务完成前为空，完成后保存工单编号',
        changed BOOLEAN NULL COMMENT '首次请求是否实际写入',
        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
        PRIMARY KEY (user_id, channel, request_key)
    ) ENGINE=InnoDB;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
                   AND table_name = 'agent_runs' AND column_name = 'resume_hash') THEN
        ALTER TABLE agent_runs ADD COLUMN resume_hash CHAR(64) CHARACTER SET ascii NULL
            COMMENT '最近一次已接收的审批号和决定摘要，下一张卡片生成时清空';
    END IF;

    INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('007_ticket_idempotency');
END$$
DELIMITER ;

CALL wp_migrate_007_ticket_idempotency();
DROP PROCEDURE wp_migrate_007_ticket_idempotency;
