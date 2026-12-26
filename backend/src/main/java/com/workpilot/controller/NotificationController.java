package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.mapper.NotificationMapper;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.TicketNotification;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 多端共用的个人收件箱。收件人只能取自登录会话，不能通过请求指定其他用户。 */
@RestController
@RequestMapping("/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private static final int PAGE_SIZE = 20;
    private final NotificationMapper notifications;

    /** 站内信分页结果，nextBefore 为空表示没有更早的通知。 */
    public record InboxPage(List<TicketNotification> items, Long nextBefore) {}

    /** 按会话 session 读取早于 before 的一页通知，返回消息列表和下一页游标。 */
    @GetMapping
    public ApiResponse<InboxPage> inbox(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @RequestParam(required = false) Long before
    ) {
        // 多查一条确认是否有下一页，游标取实际展示的最后一条。
        var rows = notifications.inbox(AuditActor.web(session).userId(), before, PAGE_SIZE + 1);
        if (rows.size() <= PAGE_SIZE) {
            return ApiResponse.ok(new InboxPage(rows, null));
        }
        return ApiResponse.ok(new InboxPage(rows.subList(0, PAGE_SIZE), rows.get(PAGE_SIZE - 1).eventId()));
    }

    /** 根据会话 session 返回本人可见的未读数，不加载工单标题。 */
    @GetMapping("/unread-count")
    public ApiResponse<Long> unreadCount(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session
    ) {
        return ApiResponse.ok(notifications.unreadCount(AuditActor.web(session).userId()));
    }

    /** 将会话 session 下的通知 eventId 标为已读，返回本次更新条数，不区分他人通知和不存在的通知。 */
    @PatchMapping("/{eventId}/read")
    public ApiResponse<Integer> read(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @PathVariable Long eventId
    ) {
        return ApiResponse.ok(notifications.markRead(AuditActor.web(session).userId(), eventId));
    }

    /** 将会话 session 下全部可见通知标为已读，返回更新条数。 */
    @PatchMapping("/read-all")
    public ApiResponse<Integer> readAll(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session
    ) {
        return ApiResponse.ok(notifications.markRead(AuditActor.web(session).userId(), null));
    }
}
