package com.workpilot.pojo.vo;

import java.time.LocalDateTime;

/** 工单处理历史中的一次有效变更。前后值为操作时的快照，不暴露内部运行号。 */
public record TicketEvent(Long id, String eventType, String actor, String actorDisplayName,
                          String source,
                          String fromValue, String toValue, LocalDateTime createdAt) {}
