-- 在业务库只读核对迁移结果，不输出密码、消息正文或令牌。
SELECT version, applied_at FROM workpilot_schema_migrations WHERE version = '002_ticket_access';

-- 初始授权应为 8 行。后续人工调整了授权时，以实际配置为准。
SELECT r.code AS role_code, p.code AS permission_code, rp.scope
FROM role_permissions rp
JOIN roles r ON r.id = rp.role_id
JOIN permissions p ON p.id = rp.permission_id
ORDER BY r.code, p.code, rp.scope;

-- 未分配部门是正常的初始状态；未匹配角色不能自动授予默认权限。
SELECT u.id, u.username, u.role_code, u.department_id,
       GROUP_CONCAT(r.code ORDER BY r.code) AS assigned_roles
FROM users u
LEFT JOIN user_roles ur ON ur.user_id = u.id
LEFT JOIN roles r ON r.id = ur.role_id
GROUP BY u.id, u.username, u.role_code, u.department_id
ORDER BY u.id;

-- 对比旧库记录数，列出需要人工确认的身份和归属数量。
SELECT COUNT(*) AS tickets,
       COUNT(CASE WHEN assignee <> '' AND assignee_id IS NULL THEN 1 END) AS unmatched_assignees,
       COUNT(*) - COUNT(created_by) AS unknown_creators,
       COUNT(*) - COUNT(handling_dept_id) AS unknown_departments
FROM tickets;

SELECT COUNT(*) AS runs, COUNT(*) - COUNT(owner_user_id) AS unknown_owners FROM agent_runs;
