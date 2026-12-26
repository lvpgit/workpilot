package com.workpilot.mapper;

import com.workpilot.pojo.vo.TicketNotification;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 投递待发事件，按收件人和当前工单权限读写个人站内信。 */
@Mapper
public interface NotificationMapper {
    String DUE = "delivered_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP";
    String VISIBLE = """
            notifications n JOIN tickets t ON t.id = n.ticket_id
            WHERE n.recipient_id = #{userId} AND
            """ + TicketMapper.CAN_READ;

    /** 无入参；按最早应投递的时间返回一批事件 ID，避免一次扫描整个积压队列。 */
    @Select("SELECT id FROM notification_outbox WHERE " + DUE + " ORDER BY next_attempt_at, id LIMIT 30")
    List<Long> dueEvents();

    /** 按事件 id 在投递事务中抢占一条到期记录，返回 1 表示本事务负责投递。 */
    @Update("UPDATE notification_outbox SET delivered_at = CURRENT_TIMESTAMP WHERE id = #{id} AND " + DUE)
    int claim(@Param("id") long id);

    /** 按事件 id 写收件箱；重复投递时保留原信和已读时间，无返回值。 */
    @Insert("""
            INSERT INTO notifications (event_id, recipient_id, ticket_id, event_type, created_at)
            SELECT id, recipient_id, ticket_id, event_type, created_at
            FROM notification_outbox WHERE id = #{id}
            ON DUPLICATE KEY UPDATE read_at = notifications.read_at
            """)
    void deliver(@Param("id") long id);

    /** 将失败事件 id 的下次尝试推迟 5、10、20 秒等，最多等 5 分钟；无返回值。 */
    @Update("""
            UPDATE notification_outbox
            SET next_attempt_at = TIMESTAMPADD(SECOND, LEAST(300, 5 * POW(2, LEAST(attempts, 6))), CURRENT_TIMESTAMP),
                attempts = attempts + 1
            WHERE id = #{id} AND
            """ + DUE)
    void postpone(@Param("id") long id);

    /** 根据登录用户 userId 返回该用户仍能查看的未读通知数。 */
    @Select("SELECT COUNT(*) FROM " + VISIBLE + " AND n.read_at IS NULL")
    long unreadCount(@Param("userId") Long userId);

    /**
     * 按事件编号倒序查询个人站内信。翻页期间到达的新通知不影响后续页。
     * @param userId 登录用户 ID
     * @param before 上一页末尾事件 ID，首页为空
     * @param limit 最多返回的记录数
     * @return 当前仍有权阅读的通知
     */
    @Select("""
            SELECT n.event_id, n.ticket_id, t.title, n.event_type, n.created_at, n.read_at FROM
            """ + VISIBLE + " AND (#{before} IS NULL OR n.event_id < #{before}) ORDER BY n.event_id DESC LIMIT #{limit}")
    List<TicketNotification> inbox(@Param("userId") Long userId, @Param("before") Long before,
                                   @Param("limit") int limit);

    /** 将 userId 的指定 eventId 标为已读，eventId 为空时处理全部可见未读信；返回本次更新条数。 */
    @Update("""
            UPDATE notifications n JOIN tickets t ON t.id = n.ticket_id
            SET n.read_at = CURRENT_TIMESTAMP
            WHERE n.recipient_id = #{userId} AND n.read_at IS NULL
              AND (#{eventId} IS NULL OR n.event_id = #{eventId}) AND
            """ + TicketMapper.CAN_READ)
    int markRead(@Param("userId") Long userId, @Param("eventId") Long eventId);
}
