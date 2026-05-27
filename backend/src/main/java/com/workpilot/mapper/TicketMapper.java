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
