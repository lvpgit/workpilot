package com.workpilot.module.ticket;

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
    List<Ticket> findAll();

    @Insert("""
            INSERT INTO tickets(title, description, priority, status)
            VALUES(#{title}, #{description}, #{priority}, 'OPEN')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    void insert(TicketInsertParam param);

    @Select("""
            SELECT id, title, description, priority, status, assignee, created_at, updated_at
            FROM tickets
            WHERE id = #{id}
            """)
    Ticket findById(Long id);

    @Update("""
            UPDATE tickets
            SET status = #{status}
            WHERE id = #{id}
            """)
    int updateStatus(@Param("id") Long id, @Param("status") String status);
}
