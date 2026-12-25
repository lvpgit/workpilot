package com.workpilot.mapper;

import com.workpilot.pojo.entity.CurrentUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 读取账号、有效部门及当前授权。只有登录查询会取出密码哈希。 */
@Mapper
public interface UserMapper {

    /**
     * 按用户名查询登录凭据。已停用的部门不参与授权。
     * @param username 登录名
     * @return 账号及密码哈希；账号不存在时返回 null
     */
    @Select("""
            SELECT u.id, u.username, u.password, u.display_name, u.enabled, d.id AS department_id
            FROM users u
            LEFT JOIN departments d ON d.id = u.department_id AND d.enabled = 1
            WHERE u.username = #{username}
            """)
    CurrentUser findByUsername(String username);

    /**
     * 用会话中的稳定用户 ID 恢复当前身份，不读取密码。
     * @param userId 用户 ID
     * @return 账号及有效部门；账号不存在时返回 null
     */
    @Select("""
            SELECT u.id, u.username, u.display_name, u.enabled, d.id AS department_id
            FROM users u
            LEFT JOIN departments d ON d.id = u.department_id AND d.enabled = 1
            WHERE u.id = #{userId}
            """)
    CurrentUser findById(Long userId);

    /**
     * 获取用户的所有角色，优先排列旧前端认识的角色。
     * @param userId 用户 ID
     * @return 按展示顺序排列的角色编码
     */
    @Select("""
            SELECT r.code FROM user_roles ur JOIN roles r ON r.id = ur.role_id
            WHERE ur.user_id = #{userId}
            ORDER BY CASE r.code WHEN 'ADMIN' THEN 1 WHEN 'OPERATOR' THEN 2 WHEN 'VIEWER' THEN 3 ELSE 4 END,
                     r.code
            """)
    List<String> findRoleCodes(Long userId);

    // 权限概览与工单 SQL 共用有效授权条件，避免部门停用后两处判断不一致。
    String ACTIVE_GRANTS = """
            FROM users u
            JOIN user_roles ur ON ur.user_id = u.id
            JOIN role_permissions rp ON rp.role_id = ur.role_id
            JOIN permissions p ON p.id = rp.permission_id
            LEFT JOIN departments d ON d.id = u.department_id AND d.enabled = 1
            WHERE u.id = #{userId} AND u.enabled = 1
              AND (rp.scope = 'ALL' OR (rp.scope = 'SELF' AND p.code NOT IN ('ticket:create', 'ticket:assign')) OR (rp.scope = 'DEPT' AND d.id IS NOT NULL))
            """;

    /**
     * 汇总当前用户可用的操作，不代替具体工单的数据范围校验。
     * @param userId 用户 ID
     * @return 去重后的权限编码，无有效部门时排除仅限部门的权限
     */
    @Select("SELECT DISTINCT p.code " + ACTIVE_GRANTS + " ORDER BY p.code")
    List<String> findPermissionCodes(Long userId);
}
