package com.workpilot.pojo.vo;

import com.workpilot.pojo.entity.AgentRun;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/** 经后端核实的操作身份。工单工具代表运行发起人，不使用工具请求中的用户名。 */
public record AuditActor(Long userId, String username, Long runId) {
    /** 从拦截器提供的会话 session 取得网页操作人，缺少身份时拒绝写入。 */
    public static AuditActor web(AuthSession session) {
        if (session == null || session.userId() == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "登录已过期，请重新登录");
        }
        return new AuditActor(session.userId(), session.username(), null);
    }

    /** 从后端运行记录 run 取得发起人和运行 ID，供异步线程记录操作。 */
    public static AuditActor agent(AgentRun run) {
        return new AuditActor(run.getOwnerUserId(), run.getOwnerUsername(), run.getId());
    }
}
