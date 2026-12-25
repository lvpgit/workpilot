package com.workpilot.service.impl;

import com.workpilot.common.RequestFingerprint;
import com.workpilot.mapper.TicketWriteMapper;
import com.workpilot.mapper.TicketWriteMapper.Key;
import com.workpilot.mapper.TicketWriteMapper.Receipt;
import com.workpilot.pojo.dto.AssignTicketRequest;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.TicketService.StatusChange;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;

/** 网页和 Agent 共用的工单写入口。回执、工单、处理历史和成功审计一起提交或回滚。 */
@Service
@Transactional
@RequiredArgsConstructor
public class TicketWriteService {
    private final TicketWriteMapper requests;
    private final TicketService tickets;

    /** 按操作人 actor、请求号 key 和创建参数 request 创建工单，重试返回第一次生成的编号。 */
    public Long create(AuditActor actor, String key, CreateTicketRequest request) {
        Key operation = key(actor, key, "CREATE", null, request);
        Receipt receipt = reserve(operation);
        if (receipt.ticketId() != null) {
            // 只重放该用户创建的编号，不因有历史回执就跳过当前权限检查。
            tickets.requirePermission(actor.userId(), "ticket:create");
            return receipt.ticketId();
        }
        Long id = tickets.create(actor, request);
        complete(operation, id, true);
        return id;
    }

    /** 按 actor、请求号 key、工单 id 和状态参数 request 流转，返回本次操作结果和可见工单。 */
    public StatusChange changeStatus(AuditActor actor, String key, Long id, UpdateTicketStatusRequest request) {
        Key operation = key(actor, key, "STATUS", id, request);
        Receipt receipt = reserve(operation);
        if (receipt.ticketId() != null) {
            // 重试不再校验已被首次写入递增的旧版本；重新读取当前有权查看的数据。
            tickets.requirePermission(actor.userId(), "ticket:change_status");
            return new StatusChange(tickets.detail(actor.userId(), id), receipt.changed());
        }
        StatusChange result = tickets.updateStatusWithResult(actor, id, request);
        complete(operation, id, result.updated());
        return result;
    }

    /** 按 actor、请求号 key、工单 id 和指派参数 request 指定处理人，返回当前可见工单。 */
    public TicketView assign(AuditActor actor, String key, Long id, AssignTicketRequest request) {
        Key operation = key(actor, key, "ASSIGN", id, request);
        if (reserve(operation).ticketId() != null) {
            // 后续处理人或可见范围可能已经变化，不向客户端重放过期的权限信息。
            tickets.requirePermission(actor.userId(), "ticket:assign");
            return tickets.detail(actor.userId(), id);
        }
        TicketView ticket = tickets.assign(actor, id, request.assigneeId(), request.version());
        complete(operation, id, ticket.version() != request.version());
        return ticket;
    }

    /** 由可信身份 actor、请求号 value、动作 action、目标 id 和参数 request 构建操作键与摘要。 */
    private Key key(AuditActor actor, String value, String action, Long id, Object request) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new ResponseStatusException(BAD_REQUEST, "请提供有效的幂等请求号");
        }
        // 入口和运行编号只取自后端，网页不能复用 Agent 的审批号。
        return new Key(actor.userId(), actor.runId() == null ? "WEB" : "AGENT", value,
                RequestFingerprint.of(actor.runId(), action, id, request));
    }

    /** 为 key 获取独占的回执，拒绝相同请求号对应不同参数的情况，返回首次结果或空回执。 */
    private Receipt reserve(Key key) {
        requests.reserve(key);
        Receipt receipt = requests.lock(key);
        if (!receipt.requestHash().equals(key.requestHash())) {
            throw new ResponseStatusException(CONFLICT, "请求号已用于其他工单操作或参数，请勿重复使用");
        }
        return receipt;
    }

    /** 将工单 id 与实际变更标志 changed 关联到 key；未能完成回执时回滚事务，无返回值。 */
    private void complete(Key key, Long id, boolean changed) {
        if (requests.complete(key, id, changed) != 1) {
            throw new IllegalStateException("保存工单操作回执失败");
        }
    }
}
