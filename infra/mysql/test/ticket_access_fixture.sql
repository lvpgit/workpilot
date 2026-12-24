-- 仅供已执行 001、002、003 的独立测试库使用，不会随 Docker 初始化自动导入。
-- 复用三个演示账号，不修改密码。所有写入都明确指定 workpilot_test 库。
SET NAMES utf8mb4;
START TRANSACTION;

INSERT INTO workpilot_test.departments (code, name)
VALUES ('OPS', '运维部'), ('FINANCE', '财务部')
ON DUPLICATE KEY UPDATE id = id;

UPDATE workpilot_test.users u
JOIN workpilot_test.departments d ON d.code = IF(u.username = 'viewer', 'FINANCE', 'OPS')
SET u.department_id = d.id
WHERE u.username IN ('admin', 'operator', 'viewer');

-- 初始权限下，viewer 只能看 A，operator 能看 A/B/D、能改 A/D，admin 能看和改全部。
INSERT INTO workpilot_test.tickets
    (title, description, priority, status, created_by, assignee, assignee_id, handling_dept_id)
SELECT sample.title, sample.description, 'MEDIUM', 'OPEN', creator.id, handler.username, handler.id, d.id
FROM (
    SELECT '[RBAC-A] 网络故障' AS title, '查看者提交，运维处理' AS description,
           'viewer' AS creator, 'operator' AS handler, 'OPS' AS department
    UNION ALL SELECT '[RBAC-B] 报销咨询', '处理人自己提交，财务负责', 'operator', NULL, 'FINANCE'
    UNION ALL SELECT '[RBAC-C] 发票核对', '与处理人和查看者都无关', 'admin', NULL, 'FINANCE'
    UNION ALL SELECT '[RBAC-D] 设备巡检', '运维负责，尚未指派处理人', 'admin', NULL, 'OPS'
) AS sample
JOIN workpilot_test.users creator ON creator.username = sample.creator
LEFT JOIN workpilot_test.users handler ON handler.username = sample.handler
JOIN workpilot_test.departments d ON d.code = sample.department
LEFT JOIN workpilot_test.tickets existing ON existing.title = sample.title
WHERE existing.id IS NULL;

COMMIT;
