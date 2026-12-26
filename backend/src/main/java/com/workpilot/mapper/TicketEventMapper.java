package com.workpilot.mapper;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketEvent;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 保存工单的业务变更，查询时按工单当前的可见范围过滤。 */
@Mapper
public interface TicketEventMapper {
    /**
     * 随工单写入同一事务，保存当时的操作人和变更前后值。
     * @param ticketId 工单编号
     * @param actor 后端已核实的发起人
     * @param type 变更类型
     * @param before 原值，创建时为空
     * @param after 新值
     * @return 无
     */
    @Insert("""
            INSERT INTO ticket_events (ticket_id, actor_user_id, actor, actor_display_name,
                                       source, run_id, event_type, from_value, to_value)
            VALUES (#{ticketId}, #{actor.userId}, #{actor.username},
                    (SELECT NULLIF(TRIM(display_name), '') FROM users WHERE id = #{actor.userId}),
                    IF(#{actor.runId} IS NULL, 'WEB', 'AGENT'), #{actor.runId}, #{type}, #{before}, #{after})
            """)
    void append(@Param("ticketId") Long ticketId, @Param("actor") AuditActor actor,
                @Param("type") String type, @Param("before") String before, @Param("after") String after);

    /**
     * 在工单事务内记录本次指派的通知，避免投递时从已变化的工单上重新推断处理人。
     * @param ticketId 工单编号
     * @param version 本次变更后的版本
     * @param type 指派或转派
     * @param recipientId 新处理人 ID
     * @return 无
     */
    @Insert("""
            INSERT INTO notification_outbox (ticket_id, ticket_version, event_type, recipient_id)
            VALUES (#{ticketId}, #{version}, #{type}, #{recipientId})
            """)
    void enqueueAssignment(@Param("ticketId") Long ticketId, @Param("version") long version,
                           @Param("type") String type, @Param("recipientId") Long recipientId);

    /**
     * 查询用户有权阅读的工单历史，不从全局审计表推断业务进度。
     * @param userId 当前用户 ID
     * @param id 工单 ID
     * @return 最新变更在前的事件列表
     */
    @Select("""
            SELECT e.id, e.event_type, e.actor, e.actor_display_name, e.source, e.from_value, e.to_value, e.created_at
            FROM ticket_events e JOIN tickets t ON t.id = e.ticket_id
            WHERE t.id = #{id} AND
            """ + TicketMapper.CAN_READ + " ORDER BY e.id DESC")
    List<TicketEvent> findVisible(@Param("userId") Long userId, @Param("id") Long id);
}
