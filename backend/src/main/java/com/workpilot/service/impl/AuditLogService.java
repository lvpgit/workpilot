package com.workpilot.service.impl;

import com.workpilot.common.RoleInterceptor;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.pojo.entity.AuditLog;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.AuditLogResponse;
import com.workpilot.pojo.vo.AuthSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** 保存业务操作和人工决策，区分发起人、调用入口与实际执行结果。 */
@Service
@RequiredArgsConstructor
public class AuditLogService {
    public static final String SYSTEM_ACTOR = "system";
    private final AuditLogMapper auditLogMapper;

    /** 为普通操作保存动作 action、资源类型和编号 resourceType/resourceId 及说明 description，无返回值。 */
    public void record(String action, String resourceType, String resourceId, String description) {
        AuditLog.AuditLogBuilder log = AuditLog.builder().actor(SYSTEM_ACTOR).source("SYSTEM");
        // 普通网页请求从拦截器取身份；无上下文的系统事件不推测发起人。
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(RoleInterceptor.CURRENT_SESSION_ATTRIBUTE) instanceof AuthSession session) {
            log = entry(AuditActor.web(session));
        }
        auditLogMapper.insert(log.action(action).resourceType(resourceType).resourceId(resourceId)
                .description(description).build());
    }

    /** 根据已验证的身份 actor 返回带来源和运行编号的日志构建器。 */
    private AuditLog.AuditLogBuilder entry(AuditActor actor) {
        // 普通读获取姓名，避免失败审计在独立事务中等待外层工单事务持有的用户行锁。
        String displayName = auditLogMapper.findActorDisplayName(actor.userId());
        return AuditLog.builder().actor(actor.username()).actorDisplayName(displayName).actorUserId(actor.userId())
                .source(actor.runId() == null ? "WEB" : "AGENT").runId(actor.runId());
    }

    /** 记录发起人 actor 的运行步骤 action 和结果 result，无返回值，不保存对话内容。 */
    public void recordRun(AuditActor actor, String action, String result) {
        auditLogMapper.insert(entry(actor).action(action).resourceType("Agent 运行记录")
                .resourceId(actor.runId().toString()).result(result).build());
    }

    /**
     * 追加一条工单审批或操作记录；成功写入时跟随业务事务提交。
     * @param actor 经后端验证的操作人
     * @param action 操作名称
     * @param ticketId 目标编号，尚未创建时为空
     * @param decision 人工决定，仅审批事件填写
     * @param result 当前步骤的结果，批准不代表工单已经写入
     * @param description 不含正文、凭据和审批留言的说明
     * @return 无
     */
    public void recordTicket(AuditActor actor, String action, Long ticketId, String decision,
                             String result, String description) {
        auditLogMapper.insert(entry(actor).action(action).resourceType("工单")
                .resourceId(ticketId == null ? null : ticketId.toString())
                .decision(decision).result(result).description(description).build());
    }

    /**
     * 单独提交失败记录，避免随工单事务回滚。只记录预定义原因，不保存原始异常。
     * @param actor 实际操作人
     * @param action 尝试的操作
     * @param ticketId 目标编号，创建时为空
     * @param error 本次业务异常
     * @return 无
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordTicketFailure(AuditActor actor, String action, Long ticketId, RuntimeException error) {
        int status = error instanceof ResponseStatusException ex ? ex.getStatusCode().value() : 500;
        String reason = switch (status) {
            case 400 -> "参数无效或状态流转不允许";
            case 403 -> "操作权限不足或超出授权范围";
            case 404 -> "工单不存在或不在可见范围内";
            case 409 -> "工单版本或权限已变化";
            default -> "工单操作异常";
        };
        recordTicket(actor, action, ticketId, null, status == 403 || status == 404 ? "DENIED" : "FAILED", reason);
    }

    /** 返回最近 limit 条日志，最多 100 条；runId 为空时查看全部来源。 */
    public List<AuditLogResponse> findRecent(int limit, Long runId) {
        return auditLogMapper.findRecent(Math.clamp(limit, 1, 100), runId).stream()
                .map(log -> new AuditLogResponse(log.getId(), log.getActor(), log.getActorDisplayName(), log.getActorUserId(),
                        log.getSource(), log.getRunId(), log.getDecision(), log.getResult(), log.getAction(),
                        log.getResourceType(), log.getResourceId(), log.getDescription(), log.getCreatedAt()))
                .toList();
    }
}
