package com.workpilot.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 管理工单请求回执。占位、读取和完成必须在同一业务事务内执行。 */
@Mapper
public interface TicketWriteMapper {
    /** 请求号在同一用户、同一入口内唯一，摘要不参与主键。 */
    record Key(Long userId, String channel, String requestKey, String requestHash) {}

    /** 首次写入的业务结果；ticketId 为空表示当前事务尚未执行工单操作。 */
    record Receipt(String requestHash, Long ticketId, Boolean changed) {}

    /** 按 key 占用唯一键；冲突时等先到的事务结束，不覆盖旧摘要。无返回值。 */
    @Insert("""
            INSERT INTO ticket_write_requests (user_id, channel, request_key, request_hash)
            VALUES (#{userId}, #{channel}, #{requestKey}, #{requestHash})
            ON DUPLICATE KEY UPDATE request_key = request_key
            """)
    void reserve(Key key);

    /** 按 key 当前读，返回已加锁的请求回执，不依赖 JDBC 对重复插入的影响行数定义。 */
    @Select("""
            SELECT request_hash, ticket_id, changed FROM ticket_write_requests
            WHERE user_id = #{userId} AND channel = #{channel} AND request_key = #{requestKey}
            FOR UPDATE
            """)
    Receipt lock(Key key);

    /** 将 key 的工单编号 ticketId 和变更标志 changed 写入空回执，返回完成的行数。 */
    @Update("""
            UPDATE ticket_write_requests SET ticket_id = #{ticketId}, changed = #{changed}
            WHERE user_id = #{key.userId} AND channel = #{key.channel}
              AND request_key = #{key.requestKey} AND ticket_id IS NULL
            """)
    int complete(@Param("key") Key key, @Param("ticketId") Long ticketId, @Param("changed") boolean changed);
}
