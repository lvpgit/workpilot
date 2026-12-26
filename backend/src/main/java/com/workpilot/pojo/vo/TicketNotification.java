package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/** 个人站内信中的工单通知。标题取自当前工单，通知类型和时间取自当时的变更。 */
public record TicketNotification(Long eventId, Long ticketId, String title, String eventType,
                                 LocalDateTime createdAt, LocalDateTime readAt) {}
