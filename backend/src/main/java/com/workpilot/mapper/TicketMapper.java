package com.workpilot.mapper;

import com.workpilot.pojo.vo.TicketView;
import com.workpilot.pojo.vo.TicketAssignee;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.entity.Ticket;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 操作工单数据，网页及 Agent 读取和更新在 SQL 中按当前用户和具体操作限定范围。 */
@Mapper
public interface TicketMapper {
    // EXISTS 只判断是否有一条匹配授权，不会因为多角色或多范围而重复返回工单。
    String MATCH_TICKET = """
            SELECT 1
            """ + UserMapper.ACTIVE_GRANTS + """
              AND (rp.scope = 'ALL'
                OR (rp.scope = 'SELF' AND (t.created_by = u.id OR t.assignee_id = u.id))
                OR (rp.scope = 'DEPT' AND t.handling_dept_id = d.id))
            """;
    String CAN_READ = "EXISTS (" + MATCH_TICKET + " AND p.code = 'ticket:read')";
    String CAN_CHANGE = "EXISTS (" + MATCH_TICKET + " AND p.code = 'ticket:change_status')";
    String CAN_ASSIGN = "t.status IN ('OPEN','IN_PROGRESS') AND EXISTS (" + MATCH_TICKET
            + " AND p.code = 'ticket:assign')";

    // 候选查询和写入共享同一条件。部门范围只能在原部门内指派，跨部门需要全部范围。
    String ELIGIBLE_ASSIGNEE = """
            AND candidate.enabled = 1
            AND (t.assignee_id IS NULL OR t.assignee_id != candidate.id)
            AND (dest.id IS NOT NULL OR (candidate.department_id IS NULL AND t.handling_dept_id IS NULL))
            AND (dest.id = t.handling_dept_id OR EXISTS (
            """ + MATCH_TICKET + """
                AND p.code = 'ticket:assign' AND rp.scope = 'ALL'))
            AND EXISTS (
                SELECT 1 FROM user_roles ur
                JOIN role_permissions rp ON rp.role_id = ur.role_id
                JOIN permissions p ON p.id = rp.permission_id
                WHERE ur.user_id = candidate.id AND p.code IN ('ticket:read', 'ticket:change_status')
                  AND (rp.scope = 'ALL' OR (dest.id IS NOT NULL AND rp.scope IN ('DEPT','SELF')))
                GROUP BY ur.user_id HAVING COUNT(DISTINCT p.code) = 2
            )
            """;

    /**
     * 确认前复用更新语句的可读、可改范围，只查是否允许，不读取工单内容。
     * @param userId 运行发起人 ID
     * @param id 目标工单 ID
     * @return 目标存在且两种范围均匹配时为真
     */
    @Select("SELECT EXISTS (SELECT 1 FROM tickets t WHERE t.id = #{id} AND " + CAN_READ + " AND " + CAN_CHANGE + ")")
    boolean canChangeStatus(@Param("userId") Long userId, @Param("id") Long id);

    /**
     * 先按可读范围过滤，再叠加可选查询条件，同时返回每张工单的写权限。
     * @param userId 经过认证的用户 ID
     * @param id 指定工单 ID，空值查询列表
     * @param keyword 标题或描述关键词
     * @param status 状态
     * @param priority 优先级
     * @param limit 工具结果上限，网页传空值
     * @return 可见的工单，按 ID 倒序排列
     */
    @Select("""
            <script>
            SELECT t.id, t.title, t.description, t.priority, t.status,
                   COALESCE(handler.username, t.assignee) AS assignee,
                   NULLIF(TRIM(handler.display_name), '') AS assignee_display_name,
                   t.created_at, t.updated_at, t.handling_dept_id, dept.name AS handling_dept_name,
            """ + CAN_CHANGE + """
                   AS can_change_status,
            """ + CAN_ASSIGN + """
                   AS can_assign, t.assignee_id, t.version
            FROM tickets t
            LEFT JOIN users handler ON handler.id = t.assignee_id
            LEFT JOIN departments dept ON dept.id = t.handling_dept_id
            WHERE
            """ + CAN_READ + """

            <if test="id != null">AND t.id = #{id}</if>
            <if test="keyword != null">
              AND (t.title LIKE CONCAT('%', #{keyword}, '%')
                OR t.description LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            <if test="status != null">AND t.status = #{status}</if>
            <if test="priority != null">AND t.priority = #{priority}</if>
            ORDER BY t.id DESC
            <if test="limit != null">LIMIT #{limit}</if>
            </script>
            """)
    List<TicketView> findVisible(@Param("userId") Long userId, @Param("id") Long id,
                                 @Param("keyword") String keyword, @Param("status") String status,
                                 @Param("priority") String priority,
                                 @Param("limit") Integer limit);

    /**
     * 查询可选的负责部门，部门权限只能选本部门，全部权限可选任意有效部门。
     * @param userId 当前用户 ID
     * @return 用户拥有创建权限的有效部门
     */
    @Select("""
            SELECT target.id, target.name FROM departments target
            WHERE target.enabled = 1 AND EXISTS (
                SELECT 1
            """ + UserMapper.ACTIVE_GRANTS + """
                AND p.code = 'ticket:create'
                AND (rp.scope = 'ALL' OR (rp.scope = 'DEPT' AND target.id = d.id))
            )
            ORDER BY target.id
            """)
    List<TicketDepartment> findCreateDepartments(@Param("userId") Long userId);

    /**
     * 由数据库再次确认创建授权和目标部门。没有有效部门的全局管理员可先创建未分配工单。
     * @param userId 当前用户 ID，同时作为创建人
     * @param departmentId 目标部门，未指定时取用户的有效部门
     * @param ticket 经过校验的工单内容，插入成功后回填主键
     * @return 成功插入一行，权限或部门无效时为零
     */
    @Insert("""
            INSERT INTO tickets (title, description, priority, status, created_by, handling_dept_id)
            SELECT #{ticket.title}, #{ticket.description}, #{ticket.priority}, 'OPEN', u.id,
                   COALESCE(#{departmentId}, d.id)
            """ + UserMapper.ACTIVE_GRANTS + """
              AND p.code = 'ticket:create'
              AND (#{departmentId} IS NULL
                OR (rp.scope = 'DEPT' AND d.id = #{departmentId})
                OR (rp.scope = 'ALL' AND EXISTS (
                    SELECT 1 FROM departments WHERE id = #{departmentId} AND enabled = 1)))
            LIMIT 1
            """)
    @Options(useGeneratedKeys = true, keyProperty = "ticket.id")
    int insertForUser(@Param("userId") Long userId, @Param("departmentId") Long departmentId,
                      @Param("ticket") Ticket ticket);

    /**
     * 版本、状态和权限均匹配才更新，版本递增与状态变更在同一条 SQL 中完成。
     * @param userId 当前用户 ID
     * @param id 工单 ID
     * @param current 原状态
     * @param target 目标状态
     * @param version 已校验的工单版本
     * @return 实际更新行数
     */
    @Update("UPDATE tickets t SET status = #{target}, version = version + 1 "
            + "WHERE t.id = #{id} AND t.version = #{version} AND t.status = #{current} AND "
            + CAN_READ + " AND " + CAN_CHANGE)
    int updateVisibleStatus(@Param("userId") Long userId, @Param("id") Long id,
                            @Param("current") String current, @Param("target") String target,
                            @Param("version") long version);

    /** 写入未命中时用当前读区分版本冲突和候选人失效。按 userId 和工单 id 返回最新可见版本，不可见时为空。 */
    @Select("SELECT t.version FROM tickets t WHERE t.id = #{id} AND " + CAN_READ + " FOR SHARE")
    Long findCurrentVersion(@Param("userId") Long userId, @Param("id") Long id);

    /**
     * 按工单范围列出能接手的账号。接手后必须既能看又能修改该工单。
     * @param userId 发起指派的用户 ID
     * @param id 工单 ID
     * @return 除当前处理人外的可选账号及其有效部门
     */
    @Select("""
            SELECT candidate.id, candidate.username, candidate.display_name, dest.name AS department_name
            FROM tickets t CROSS JOIN users candidate
            LEFT JOIN departments dest ON dest.id = candidate.department_id AND dest.enabled = 1
            WHERE t.id = #{id} AND
            """ + CAN_READ + " AND " + CAN_ASSIGN + " " + ELIGIBLE_ASSIGNEE
            + " ORDER BY dest.name, candidate.display_name, candidate.id")
    List<TicketAssignee> findAssignees(@Param("userId") Long userId, @Param("id") Long id);

    /**
     * 重新核验版本、双方权限及原归属，原子更新用户 ID、兼容旧接口的用户名和负责部门。
     * @param userId 实际操作人 ID
     * @param ticket 本次操作刚读取的工单
     * @param assigneeId 目标处理人 ID
     * @return 更新成功为 1，目标无效或原状态、归属、权限发生变化为 0
     */
    @Update("""
            UPDATE tickets t JOIN users candidate ON candidate.id = #{assigneeId}
            LEFT JOIN departments dest ON dest.id = candidate.department_id AND dest.enabled = 1
            SET t.assignee_id = candidate.id, t.assignee = candidate.username,
                t.handling_dept_id = dest.id, t.version = t.version + 1
            WHERE t.id = #{ticket.id} AND t.version = #{ticket.version} AND t.status = #{ticket.status}
              AND t.assignee_id <=> #{ticket.assigneeId}
              AND t.handling_dept_id <=> #{ticket.handlingDeptId} AND
            """ + CAN_READ + " AND " + CAN_ASSIGN + " " + ELIGIBLE_ASSIGNEE)
    int assign(@Param("userId") Long userId, @Param("ticket") TicketView ticket,
               @Param("assigneeId") Long assigneeId);
}
