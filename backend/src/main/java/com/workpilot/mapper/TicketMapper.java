package com.workpilot.mapper;

import com.workpilot.pojo.vo.TicketView;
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
            SELECT t.id, t.title, t.description, t.priority, t.status, t.assignee,
                   t.created_at, t.updated_at, t.handling_dept_id, dept.name AS handling_dept_name,
            """ + CAN_CHANGE + """
                   AS can_change_status
            FROM tickets t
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
     * 更新时重新检查可读范围、修改范围和原状态，防止查询之后工单归属或状态发生变化。
     * @param userId 当前用户 ID
     * @param id 工单 ID
     * @param current 原状态
     * @param target 目标状态
     * @return 实际更新行数
     */
    @Update("UPDATE tickets t SET status = #{target} WHERE t.id = #{id} AND t.status = #{current} AND "
            + CAN_READ + " AND " + CAN_CHANGE)
    int updateVisibleStatus(@Param("userId") Long userId, @Param("id") Long id,
                            @Param("current") String current, @Param("target") String target);
}
