-- 在 003 之后执行。旧工单从迁移后的首次变更开始留痕，不根据当前字段猜测历史。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_events (
    id            BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_id     BIGINT NOT NULL,
    event_type    VARCHAR(32) NOT NULL COMMENT 'CREATED / ASSIGNED / REASSIGNED / STATUS_CHANGED',
    actor_user_id BIGINT NOT NULL,
    actor         VARCHAR(64) NOT NULL,
    source        VARCHAR(16) NOT NULL,
    run_id        BIGINT NULL,
    from_value    VARCHAR(255) NULL COMMENT '原状态或原处理人及部门快照',
    to_value      VARCHAR(255) NOT NULL COMMENT '新状态或新处理人及部门快照',
    created_at    TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_ticket_events_ticket (ticket_id, id),
    CONSTRAINT fk_ticket_events_ticket FOREIGN KEY (ticket_id) REFERENCES tickets (id)
);

-- 版本登记与授权同事务提交，重跑脚本不会恢复管理员后来撤销的权限。
START TRANSACTION;
INSERT IGNORE INTO workpilot_schema_migrations (version) VALUES ('004_ticket_collaboration');
SET @install_ticket_assignment = ROW_COUNT();

INSERT INTO permissions (code, name)
SELECT 'ticket:assign', '指派工单' WHERE @install_ticket_assignment = 1
AND NOT EXISTS (SELECT 1 FROM permissions WHERE code = 'ticket:assign');

INSERT INTO role_permissions (role_id, permission_id, scope)
SELECT r.id, p.id, IF(r.code = 'ADMIN', 'ALL', 'DEPT')
FROM roles r JOIN permissions p ON p.code = 'ticket:assign'
WHERE @install_ticket_assignment = 1 AND r.code IN ('ADMIN', 'OPERATOR');
COMMIT;
