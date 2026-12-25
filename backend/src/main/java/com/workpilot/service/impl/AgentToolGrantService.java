package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.service.impl.AgentClient.AgentStreamHumanInterruptEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/** 管理单次 Agent 执行的工单委托。凭据只关联运行，不缓存用户权限。 */
@Service
@RequiredArgsConstructor
public class AgentToolGrantService {
    public static final String HEADER = "X-Agent-Tool-Grant";
    private static final String GRANT = "workpilot:agent:grant:";
    private static final String PENDING = "workpilot:agent:pending:";
    private static final Duration TTL = Duration.ofMinutes(10);

    private final StringRedisTemplate redis;
    private final AgentRunMapper runs;
    private final ObjectMapper json;

    private final AuditLogService audit;
    private final TicketService tickets;

    /** 审批页只读信息；版本和处理人来自同一次授权查询，不写进可编辑参数。 */
    public record TicketSnapshot(String approvalId, Long id, String title, String status, String assignee, long version) {}

    /** 一次性写许可核验结果。创建工单没有旧版本，只有状态变更需要版本号。 */
    public record VerifiedWrite(AuditActor actor, Long ticketVersion, String approvalId) {}

    /** 后端暂存的动作。工单版本和审批编号独立保存，不允许通过编辑 payload 覆盖。 */
    public record Action(String tool, Map<String, Object> payload, Long ticketVersion, String approvalId) {
        /** 从本次操作取得目标工单 ID；创建或编号无效时返回空。 */
        private Long ticketId() {
            if (!"update_ticket_status".equals(tool)) {
                return null;
            }
            try {
                return Long.valueOf(String.valueOf(payload.get("ticket_id")).strip());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        /** 返回固定的中文操作名称，避免在日志中拼接模型输出。 */
        private String label() {
            return switch (tool) {
                case "create_ticket" -> "工单创建";
                case "update_ticket_status" -> "工单状态更新";
                default -> "工具操作";
            };
        }
    }

    /**
     * 保存发起人 actor 本次中断 event 的草稿，绑定后端生成的 approvalId，返回可见的状态修改快照或空。
     */
    public TicketSnapshot remember(AuditActor actor, AgentStreamHumanInterruptEvent event, String approvalId) {
        Action draft = new Action(event.actionType(), event.payload(), null, approvalId);
        TicketSnapshot snapshot = null;
        if ("update_ticket_status".equals(draft.tool())) {
            // 只在展示前读取一次。恢复时不能用最新版本替换用户看到的版本。
            var ticket = tickets.approvalTicket(actor.userId(), draft.ticketId());
            if (ticket != null) {
                draft = new Action(draft.tool(), draft.payload(), ticket.version(), approvalId);
                snapshot = new TicketSnapshot(approvalId, ticket.id(), ticket.title(), ticket.status(),
                        ticket.assigneeLabel(), ticket.version());
            }
        }
        redis.opsForValue().set(PENDING + actor.runId(), encode(draft), Duration.ofDays(1));
        audit.recordTicket(actor, "申请" + draft.label(), draft.ticketId(), null, "WAITING", "等待人工确认");
        return snapshot;
    }

    /** 按运行 runId 核对用户提交的卡片编号 approvalId。旧卡片不能消费新审批，无返回值。 */
    public void requireCurrentApproval(Long runId, String approvalId) {
        // 同一 run 可能再次暂停。先比对卡片，再由运行表的条件更新决定谁能消费草稿。
        String raw = redis.opsForValue().get(PENDING + runId);
        if (raw != null && !Objects.equals(decode(raw).approvalId(), approvalId)) {
            throw new ResponseStatusException(CONFLICT, "审批信息已变化，请核对当前确认卡片");
        }
    }

    /**
     * 消费当前中断的草稿并记录人工决定，和后续工具执行结果分开保存。
     * @param actor 通过运行归属校验的审批人
     * @param resume 后端校验并规范化的人工决定
     * @return 已批准的最终动作；拒绝或草稿失效时为空，恢复时仍可继续对话
     */
    public Action review(AuditActor actor, Map<String, Object> resume) {
        String type = (String) resume.get("type");
        String raw = redis.opsForValue().getAndDelete(PENDING + actor.runId());
        if (raw == null) {
            audit.recordTicket(actor, "人工审批", null, type, "DENIED", "确认信息已过期或已处理，未授权写入");
            return null;
        }
        Action draft = decode(raw);
        String action = "审批" + draft.label();
        if (!"approve".equals(type) && !"edit".equals(type)) {
            audit.recordTicket(actor, action, draft.ticketId(), type, "CANCELLED", "人工拒绝，未授权写入");
            return null;
        }
        // 只合并草稿已有字段。日志关联最终目标，原目标由待审批记录保留。
        Map<String, Object> fields = new HashMap<>(draft.payload());
        if ("edit".equals(type) && resume.get("payload") instanceof Map<?, ?> edits) {
            fields.replaceAll((name, value) -> edits.get(name) != null ? edits.get(name) : value);
        }
        Action approved = new Action(draft.tool(), fields, draft.ticketVersion(), draft.approvalId());
        if ("update_ticket_status".equals(draft.tool())) {
            if (draft.ticketVersion() == null || draft.approvalId() == null) {
                audit.recordTicket(actor, action, draft.ticketId(), type, "DENIED", "缺少有效的工单审批快照");
                return null;
            }
            if (!draft.ticketId().equals(approved.ticketId())) {
                // 新工单没有经过展示，本次只允许恢复到下一次中断，不签发写许可。
                audit.recordTicket(actor, action, draft.ticketId(), type, "CANCELLED", "已更换工单，需重新确认");
                return null;
            }
        }
        audit.recordTicket(actor, action, approved.ticketId(), type, "APPROVED", "已确认，执行时仍需校验权限");
        return approved;
    }

    /** 为运行 runId 签发临时凭据，只有 approved 非空时额外允许一次匹配的写操作，返回凭据。 */
    public String issue(Long runId, Action approved) {
        String token = UUID.randomUUID().toString().replace("-", "");
        String key = GRANT + token;
        if (approved != null) {
            redis.opsForValue().set(key + ":write", encode(approved), TTL);
        }
        redis.opsForValue().set(key, runId.toString(), TTL);
        return token;
    }

    /** 撤销执行凭据 token，记录已批准但未收到写请求的操作，无返回值。 */
    public void revoke(String token) {
        String runId = redis.opsForValue().getAndDelete(GRANT + token);
        String unused = redis.opsForValue().getAndDelete(GRANT + token + ":write");
        if (runId == null || unused == null) {
            return;
        }
        // AI 服务可能在工具绑定时就阻止调用。只描述结束时查到的授权，不能推断具体失败原因。
        AuditActor actor = runs.findRunningActor(Long.valueOf(runId));
        if (actor != null) {
            Action action = decode(unused);
            boolean allowed = tickets.availableTools(actor.userId(), action.ticketId()).contains(action.tool());
            audit.recordTicket(actor, action.label(), action.ticketId(), null, "NOT_EXECUTED",
                    allowed ? "未收到已确认的工单写请求" : "未收到写请求，执行结束时无此操作权限或目标不可访问");
        }
    }

    /** 从内部请求凭据 token 取得当前有效的运行发起人 ID。 */
    public Long requireOwner(String token) {
        return requireActor(token).userId();
    }

    /** 核对凭据 token 所属运行和账号，返回后端确认的操作人和运行 ID。 */
    private AuditActor requireActor(String token) {
        if (token == null || !token.matches("[a-f0-9]{32}")) {
            throw new ResponseStatusException(UNAUTHORIZED, "缺少有效的 Agent 工单委托");
        }
        String runId = redis.opsForValue().get(GRANT + token);
        AuditActor actor = runId == null ? null : runs.findRunningActor(Long.valueOf(runId));
        if (actor == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "Agent 工单委托已失效");
        }
        return actor;
    }

    /** 核对凭据 token 和创建请求 request，返回操作人和后端签发的审批号。 */
    public VerifiedWrite requireCreate(String token, CreateTicketRequest request) {
        return consume(token, "create_ticket", null, action -> request.handlingDeptId() == null
                && field(action, "title").equals(request.title())
                && field(action, "description").equals(request.description())
                && field(action, "priority").toUpperCase(Locale.ROOT).equals(request.priority()));
    }

    /** 核对凭据 token、工单编号 id 及目标状态 status，返回已核实的操作人及审批版本。 */
    public VerifiedWrite requireChange(String token, Long id, String status) {
        return consume(token, "update_ticket_status", id, action -> action.ticketVersion() != null
                && field(action, "ticket_id").equals(id.toString())
                && field(action, "status").toUpperCase(Locale.ROOT).equals(status));
    }

    /**
     * 原子消费写许可，拒绝重放以及不符合人工决定的写入。
     * @param token 执行凭据
     * @param tool 后端接口对应的工具名
     * @param ticketId 实际请求的目标工单，创建时为空
     * @param matches 最终请求与批准参数的比较规则
     * @return 实际操作人和审批时绑定的版本
     */
    private VerifiedWrite consume(String token, String tool, Long ticketId, Predicate<Action> matches) {
        AuditActor actor = requireActor(token);
        String raw = redis.opsForValue().getAndDelete(GRANT + token + ":write");
        Action action = raw == null ? null : decode(raw);
        if (action != null && action.approvalId() != null && tool.equals(action.tool()) && matches.test(action)) {
            return new VerifiedWrite(actor, action.ticketVersion(), action.approvalId());
        }
        String reason = action == null ? "该工单操作未获确认、已过期或已执行" : "工具或参数与人工确认不一致";
        audit.recordTicket(actor, "校验工单委托", ticketId, null, "DENIED", reason);
        throw new ResponseStatusException(FORBIDDEN, reason);
    }

    /** 读取动作 action 的字段 name，返回与工具侧一致的去空白文本。 */
    private String field(Action action, String name) {
        Object value = action.payload().get(name);
        return value == null ? "" : value.toString().strip();
    }

    /** 将动作 action 转为 Redis 保存的 JSON 字符串。 */
    private String encode(Action action) {
        try {
            return json.writeValueAsString(action);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法保存工单确认信息", ex);
        }
    }

    /** 解析 Redis 中的 JSON 字符串 raw，返回服务端保存的动作。 */
    private Action decode(String raw) {
        try {
            return json.readValue(raw, Action.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法读取工单确认信息", ex);
        }
    }
}
