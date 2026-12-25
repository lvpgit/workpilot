-- 仅供本地演示，手动执行。不会创建工单、迁移旧工单或设置登录密码。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS wp_seed_ticket_demo;
DELIMITER $$

-- 初始化两个演示部门及处理人。无入参和返回值；同名数据冲突时整批回滚。
CREATE PROCEDURE wp_seed_ticket_demo()
SQL SECURITY INVOKER
seed: BEGIN
    DECLARE operator_role BIGINT;
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        RESIGNAL;
    END;

    IF DATABASE() NOT IN ('workpilot', 'workpilot_test') OR NOT EXISTS (
        SELECT 1 FROM workpilot_schema_migrations WHERE version = '004_ticket_collaboration'
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请先确认本地演示库并完成工单协作迁移 004';
    END IF;

    START TRANSACTION;
    -- 只替换初始名称，已部署的演示库也能补齐姓名，不覆盖用户自定义名称。
    UPDATE users
    SET display_name = CASE username
        WHEN 'admin' THEN '陈明'
        WHEN 'operator' THEN '张伟'
        WHEN 'viewer' THEN '刘洋'
        WHEN 'ops_demo' THEN '李强'
        WHEN 'finance_demo' THEN '王芳'
    END
    WHERE (BINARY username = 'admin' AND BINARY display_name = 'System Admin')
       OR (BINARY username = 'operator' AND BINARY display_name IN ('Operator', 'OPERATOR'))
       OR (BINARY username = 'viewer' AND BINARY display_name IN ('Viewer', 'VIEWER'))
       OR (BINARY username = 'ops_demo' AND BINARY display_name = '运维部处理人')
       OR (BINARY username = 'finance_demo' AND BINARY display_name = '财务部处理人');

    -- 两个演示账号已经创建时不重复部署，也不恢复后来撤销的角色、部门或登录状态。
    IF EXISTS (SELECT 1 FROM users WHERE username IN ('ops_demo', 'finance_demo')) THEN
        IF (SELECT COUNT(*) FROM users u JOIN departments d ON d.id = u.department_id
            WHERE (u.username = 'ops_demo' AND d.code = 'OPS')
               OR (u.username = 'finance_demo' AND d.code = 'FINANCE')) = 2 THEN
            COMMIT;
            LEAVE seed;
        END IF;
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '演示账号已存在或归属不符，请人工核对';
    END IF;

    SET operator_role = (SELECT id FROM roles WHERE code = 'OPERATOR');
    IF operator_role IS NULL OR (SELECT COUNT(DISTINCT u.id)
        FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN roles r ON r.id = ur.role_id
        WHERE (u.username = 'operator' AND r.code = 'OPERATOR')
           OR (u.username = 'viewer' AND r.code = 'VIEWER')) != 2 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '缺少预期的演示账号或角色';
    END IF;

    -- 不接管同名业务部门，不更改已有部门的名称或启用状态。
    IF EXISTS (SELECT 1 FROM departments
        WHERE (code IN ('OPS', 'FINANCE') OR name IN ('运维部', '财务部'))
          AND (enabled = 0 OR NOT ((code = 'OPS' AND name = '运维部')
                               OR (code = 'FINANCE' AND name = '财务部')))) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '演示部门已停用或名称、编码冲突';
    END IF;
    INSERT INTO departments (code, name) VALUES ('OPS', '运维部'), ('FINANCE', '财务部')
    ON DUPLICATE KEY UPDATE id = id;

    -- 仅补齐原演示账号的空部门，不移动已有成员，不修改管理员的部门和任何旧账号的密码。
    IF EXISTS (SELECT 1 FROM users u JOIN departments d ON u.department_id = d.id
        WHERE (u.username = 'operator' AND d.code != 'OPS')
           OR (u.username = 'viewer' AND d.code != 'FINANCE')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '原演示账号已属于其他部门，取消初始化';
    END IF;
    UPDATE users u JOIN departments d ON d.code = IF(u.username = 'operator', 'OPS', 'FINANCE')
    SET u.department_id = d.id
    WHERE u.username IN ('operator', 'viewer') AND u.department_id IS NULL;

    -- 与 001 一样留空待初始化。只有显式执行 --setup-passwords 后新账号才能登录。
    INSERT INTO users (username, password, display_name, role_code, department_id)
    SELECT IF(code = 'OPS', 'ops_demo', 'finance_demo'), '', IF(code = 'OPS', '李强', '王芳'), 'OPERATOR', id
    FROM departments WHERE code IN ('OPS', 'FINANCE');

    INSERT INTO user_roles (user_id, role_id)
    SELECT id, operator_role FROM users WHERE username IN ('ops_demo', 'finance_demo');
    COMMIT;
END$$
DELIMITER ;

CALL wp_seed_ticket_demo();
DROP PROCEDURE wp_seed_ticket_demo;
