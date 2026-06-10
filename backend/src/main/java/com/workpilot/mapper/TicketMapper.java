package com.workpilot.mapper;

import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.pojo.entity.Ticket;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface TicketMapper {
    @Select("""
            SELECT id, title, description, priority, status, assignee, created_at, updated_at
            FROM tickets
            ORDER BY id DESC
            """)
    List<TicketResponse> findAll();

    /**
     * 按 Agent 工具传入的过滤条件搜索工单，使用参数化 SQL 避免拼接查询条件。
     */
    @Select("""
            <script>
            SELECT id, title, description, priority, status, assignee, created_at, updated_at
            FROM tickets
            WHERE 1 = 1
            <if test="keyword != null and keyword != ''">
              AND (
                title LIKE CONCAT('%', #{keyword}, '%')
                OR description LIKE CONCAT('%', #{keyword}, '%')
              )
            </if>
            <if test="status != null and status != ''">
              AND status = #{status}
            </if>
            <if test="priority != null and priority != ''">
              AND priority = #{priority}
            </if>
            <if test="id != null and id != ''">
              AND id = #{id}
            </if>
            ORDER BY id DESC
            LIMIT #{limit}
            </script>
            """)
    List<Ticket> search(
            @Param("keyword") int id,
            @Param("keyword") String keyword,
            @Param("status") String status,
            @Param("priority") String priority,
            @Param("limit") int limit
    );

    @Insert("""
            INSERT INTO tickets(title, description, priority, status)
            VALUES(#{title}, #{description}, #{priority}, 'OPEN')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(Ticket param);

    @Select("""
            SELECT id, title, description, priority, status, assignee, created_at, updated_at
            FROM tickets
            WHERE id = #{id}
            """)
    TicketResponse findById(Long id);

    @Update("""
            UPDATE tickets
            SET status = #{status}
            WHERE id = #{id}
            """)
    int updateStatus(@Param("id") Long id, @Param("status") String status);
}
