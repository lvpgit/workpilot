-- 姓名只在写入时保存。旧记录无可靠的历史姓名，不用当前姓名反向填充。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_migrate_005_actor_display_names;
DELIMITER $$

-- 为审计和工单事件增加姓名快照。无入参、无返回值；可在部分 DDL 已提交后重试。
CREATE PROCEDURE wp_migrate_005_actor_display_names()
SQL SECURITY INVOKER
BEGIN
    IF NOT EXISTS (SELECT 1 FROM workpilot_schema_migrations WHERE version = '004_ticket_collaboration') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请先执行工单协作迁移 004';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'audit_logs' AND column_name = 'actor_display_name') THEN
        ALTER TABLE audit_logs ADD COLUMN actor_display_name VARCHAR(128) NULL;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'ticket_events' AND column_name = 'actor_display_name') THEN
        -- 指派快照同时容纳姓名（128）、账号（64）、部门（128）和分隔符。
        ALTER TABLE ticket_events
            ADD COLUMN actor_display_name VARCHAR(128) NULL,
            MODIFY COLUMN from_value VARCHAR(384) NULL COMMENT '原状态或原处理人及部门快照',
            MODIFY COLUMN to_value VARCHAR(384) NOT NULL COMMENT '新状态或新处理人及部门快照';
    END IF;

    INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('005_actor_display_names');
END$$
DELIMITER ;

CALL wp_migrate_005_actor_display_names();
DROP PROCEDURE wp_migrate_005_actor_display_names;
