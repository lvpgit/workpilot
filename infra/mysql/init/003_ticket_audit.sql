-- 在 002 之后执行。旧记录没有可靠的用户 ID 和来源，保留 NULL，不按用户名猜测。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_migrate_003_ticket_audit;
DELIMITER $$

-- 无入参、无返回值。一次 ALTER 增加审计字段和索引，允许在 DDL 提交后重试版本登记。
CREATE PROCEDURE wp_migrate_003_ticket_audit()
SQL SECURITY INVOKER
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'audit_logs' AND column_name = 'actor_user_id') THEN
        ALTER TABLE audit_logs
            ADD COLUMN actor_user_id BIGINT NULL,
            ADD COLUMN source VARCHAR(16) NULL,
            ADD COLUMN run_id BIGINT NULL,
            ADD COLUMN decision VARCHAR(16) NULL,
            ADD COLUMN result VARCHAR(24) NULL,
            ADD INDEX idx_audit_run (run_id, id);
    END IF;
    INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('003_ticket_audit');
END$$
DELIMITER ;

CALL wp_migrate_003_ticket_audit();
DROP PROCEDURE wp_migrate_003_ticket_audit;
