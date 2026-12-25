-- 新旧工单均从版本 0 起步，重复执行不重置已经发生的变更。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_migrate_006_ticket_version;
DELIMITER $$

-- 增加工单乐观锁版本并登记迁移。无入参、无返回值。
CREATE PROCEDURE wp_migrate_006_ticket_version()
SQL SECURITY INVOKER
BEGIN
    IF NOT EXISTS (SELECT 1 FROM workpilot_schema_migrations WHERE version = '005_actor_display_names') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请先执行姓名快照迁移 005';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                   WHERE table_schema = DATABASE() AND table_name = 'tickets' AND column_name = 'version') THEN
        ALTER TABLE tickets ADD COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT '每次有效变更后加一';
    END IF;

    INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('006_ticket_version');
END$$
DELIMITER ;

CALL wp_migrate_006_ticket_version();
DROP PROCEDURE wp_migrate_006_ticket_version;
