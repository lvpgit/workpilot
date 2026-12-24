-- 新库由 Docker 在 001 之后执行。已有库备份、暂停写入后，只执行本文件。
-- 使用支持 DELIMITER 的 MySQL 客户端，当前库应已有 users、tickets、agent_runs。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS workpilot_schema_migrations
(
    version    VARCHAR(64) PRIMARY KEY,
    applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

DROP PROCEDURE IF EXISTS wp_migrate_002_ticket_access;
DELIMITER $$

-- 只迁移一次工单权限及已有账号的身份关联，避免重跑时恢复后来撤销的授权。
-- 无入参、无返回值；成功后写入版本记录，数据回填失败则回滚并抛出原始错误。
CREATE PROCEDURE wp_migrate_002_ticket_access()
SQL SECURITY INVOKER
migration: BEGIN
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        RESIGNAL;
    END;

    IF EXISTS (SELECT 1 FROM workpilot_schema_migrations WHERE version = '002_ticket_access') THEN
        LEAVE migration;
    END IF;

    CREATE TABLE IF NOT EXISTS departments
    (
        id      BIGINT PRIMARY KEY AUTO_INCREMENT,
        code    VARCHAR(64) NOT NULL UNIQUE,
        name    VARCHAR(128) NOT NULL,
        enabled BOOLEAN NOT NULL DEFAULT TRUE
    );

    CREATE TABLE IF NOT EXISTS roles
    (
        id   BIGINT PRIMARY KEY AUTO_INCREMENT,
        code VARCHAR(32) NOT NULL UNIQUE,
        name VARCHAR(64) NOT NULL
    );

    CREATE TABLE IF NOT EXISTS permissions
    (
        id   BIGINT PRIMARY KEY AUTO_INCREMENT,
        code VARCHAR(64) NOT NULL UNIQUE,
        name VARCHAR(64) NOT NULL
    );

    CREATE TABLE IF NOT EXISTS user_roles
    (
        user_id BIGINT NOT NULL,
        role_id BIGINT NOT NULL,
        PRIMARY KEY (user_id, role_id),
        FOREIGN KEY (user_id) REFERENCES users (id),
        FOREIGN KEY (role_id) REFERENCES roles (id)
    );

    -- 范围绑定到具体操作，例如同一角色可查看本人工单，但只能修改本部门工单。
    CREATE TABLE IF NOT EXISTS role_permissions
    (
        role_id       BIGINT NOT NULL,
        permission_id BIGINT NOT NULL,
        scope         ENUM('SELF', 'DEPT', 'ALL') NOT NULL COMMENT '本人相关、本部门、全部',
        PRIMARY KEY (role_id, permission_id, scope),
        FOREIGN KEY (role_id) REFERENCES roles (id),
        FOREIGN KEY (permission_id) REFERENCES permissions (id)
    );

    -- MySQL DDL 会隐式提交。每张表用一条原子 ALTER，按同一条语句创建的外键判断是否已完成。
    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
                   WHERE constraint_schema = DATABASE() AND table_name = 'users'
                     AND constraint_name = 'fk_users_department') THEN
        ALTER TABLE users
            ADD COLUMN department_id BIGINT NULL COMMENT '未分配时不享有部门范围',
            ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
            ADD CONSTRAINT fk_users_department FOREIGN KEY (department_id) REFERENCES departments (id);
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
                   WHERE constraint_schema = DATABASE() AND table_name = 'tickets'
                     AND constraint_name = 'fk_tickets_department') THEN
        ALTER TABLE tickets
            ADD COLUMN created_by BIGINT NULL COMMENT '创建人用户 ID',
            ADD COLUMN assignee_id BIGINT NULL COMMENT '当前处理人用户 ID',
            ADD COLUMN handling_dept_id BIGINT NULL COMMENT '负责部门，由业务明确指定',
            ADD CONSTRAINT fk_tickets_creator FOREIGN KEY (created_by) REFERENCES users (id),
            ADD CONSTRAINT fk_tickets_assignee FOREIGN KEY (assignee_id) REFERENCES users (id),
            ADD CONSTRAINT fk_tickets_department FOREIGN KEY (handling_dept_id) REFERENCES departments (id);
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
                   WHERE constraint_schema = DATABASE() AND table_name = 'agent_runs'
                     AND constraint_name = 'fk_agent_runs_owner') THEN
        ALTER TABLE agent_runs
            ADD COLUMN owner_user_id BIGINT NULL COMMENT '发起运行的用户 ID',
            ADD CONSTRAINT fk_agent_runs_owner FOREIGN KEY (owner_user_id) REFERENCES users (id);
    END IF;

    START TRANSACTION;

    INSERT INTO roles (code, name)
    VALUES ('VIEWER', '查看者'), ('OPERATOR', '处理人'), ('ADMIN', '管理员');

    INSERT INTO permissions (code, name)
    VALUES ('ticket:read', '查看工单'),
           ('ticket:create', '创建工单'),
           ('ticket:change_status', '修改工单状态');

    -- 用编码关联，不依赖各环境的自增 ID。
    INSERT INTO role_permissions (role_id, permission_id, scope)
    SELECT r.id, p.id, grants.scope
    FROM (
        SELECT 'VIEWER' AS role_code, 'ticket:read' AS permission_code, 'SELF' AS scope
        UNION ALL SELECT 'OPERATOR', 'ticket:read',          'SELF'
        UNION ALL SELECT 'OPERATOR', 'ticket:read',          'DEPT'
        UNION ALL SELECT 'OPERATOR', 'ticket:create',        'DEPT'
        UNION ALL SELECT 'OPERATOR', 'ticket:change_status', 'DEPT'
        UNION ALL SELECT 'ADMIN',    'ticket:read',          'ALL'
        UNION ALL SELECT 'ADMIN',    'ticket:create',        'ALL'
        UNION ALL SELECT 'ADMIN',    'ticket:change_status', 'ALL'
    ) AS grants
    JOIN roles r ON r.code = grants.role_code
    JOIN permissions p ON p.code = grants.permission_code;

    -- 只迁移已有的三种角色，未知编码留待人工核实。
    INSERT INTO user_roles (user_id, role_id)
    SELECT u.id, r.id
    FROM users u
    JOIN roles r ON CAST(UPPER(TRIM(u.role_code)) AS BINARY) = CAST(r.code AS BINARY);

    -- 只按唯一用户名精确匹配，不用显示名猜测身份，不推断创建人和部门。
    -- 显式保留 updated_at，避免历史记录因迁移而被误认为刚发生变更。
    UPDATE tickets t
    JOIN users u ON CAST(t.assignee AS BINARY) = CAST(u.username AS BINARY)
    SET t.assignee_id = u.id, t.updated_at = t.updated_at
    WHERE t.assignee_id IS NULL AND t.assignee <> '';

    UPDATE agent_runs a
    JOIN users u ON CAST(a.owner_username AS BINARY) = CAST(u.username AS BINARY)
    SET a.owner_user_id = u.id, a.updated_at = a.updated_at
    WHERE a.owner_user_id IS NULL AND a.owner_username <> '' AND u.created_at <= a.created_at;

    INSERT INTO workpilot_schema_migrations (version) VALUES ('002_ticket_access');
    COMMIT;
END$$
DELIMITER ;

CALL wp_migrate_002_ticket_access();
DROP PROCEDURE wp_migrate_002_ticket_access;
