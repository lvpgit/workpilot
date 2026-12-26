-- 工单与待投递事件同时提交，站内信由后台任务另行投递。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_migrate_008_ticket_notifications;
DELIMITER $$

-- 新增待投递事件和个人收件箱。无入参、无返回值；重复执行保留消息和已读状态。
CREATE PROCEDURE wp_migrate_008_ticket_notifications()
SQL SECURITY INVOKER
BEGIN
    IF NOT EXISTS (SELECT 1 FROM workpilot_schema_migrations WHERE version = '007_ticket_idempotency') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请先执行工单幂等迁移 007';
    END IF;

    CREATE TABLE IF NOT EXISTS notification_outbox (
        id BIGINT PRIMARY KEY AUTO_INCREMENT,
        ticket_id BIGINT NOT NULL,
        ticket_version BIGINT NOT NULL,
        event_type VARCHAR(32) NOT NULL,
        recipient_id BIGINT NOT NULL COMMENT '本次变更时的新处理人',
        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
        delivered_at TIMESTAMP NULL,
        attempts INT NOT NULL DEFAULT 0 COMMENT '投递失败次数',
        next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
        UNIQUE KEY uk_assignment_version (ticket_id, ticket_version),
        KEY idx_pending (delivered_at, next_attempt_at, id)
    ) ENGINE=InnoDB;

    -- 不复制工单正文，读取时按当前权限关联工单。
    CREATE TABLE IF NOT EXISTS notifications (
        event_id BIGINT NOT NULL COMMENT 'notification_outbox.id',
        recipient_id BIGINT NOT NULL,
        ticket_id BIGINT NOT NULL,
        event_type VARCHAR(32) NOT NULL,
        created_at TIMESTAMP NOT NULL COMMENT '指派或转派的时间',
        read_at TIMESTAMP NULL,
        PRIMARY KEY (recipient_id, event_id),
        KEY idx_unread (recipient_id, read_at, ticket_id)
    ) ENGINE=InnoDB;

    INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('008_ticket_notifications');
END$$
DELIMITER ;

CALL wp_migrate_008_ticket_notifications();
DROP PROCEDURE wp_migrate_008_ticket_notifications;
