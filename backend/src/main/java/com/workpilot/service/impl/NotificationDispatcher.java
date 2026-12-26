package com.workpilot.service.impl;

import com.workpilot.mapper.NotificationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 定时将已提交的工单事件投递到站内信。数据库保存进度，应用重启无需恢复内存队列。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationDispatcher {
    private final NotificationMapper notifications;
    private final TransactionTemplate transactions;

    /** 无入参和返回值；逐条提交，单封通知失败时延迟重试，不影响同批其他通知。 */
    @Scheduled(fixedDelay = 5000)
    public void dispatch() {
        for (long id : notifications.dueEvents()) {
            try {
                // 条件更新和写信共用一次提交。崩溃或写信异常时，已投递标记也会回滚。
                transactions.executeWithoutResult(status -> {
                    if (notifications.claim(id) == 1) {
                        notifications.deliver(id);
                    }
                });
            } catch (RuntimeException error) {
                log.warn("站内信投递失败，事件编号={}", id, error);
                // 原事务已经回滚。此时事件才可由下一轮或其他实例重新投递。
                notifications.postpone(id);
            }
        }
    }
}
