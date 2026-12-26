package com.workpilot.service.impl;

import com.workpilot.mapper.TicketEventMapper;
import com.workpilot.mapper.TicketMapper;
import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketAssignee;
import com.workpilot.pojo.vo.TicketEvent;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.vo.TicketView;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import com.workpilot.other.TicketStatus;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.pojo.entity.Ticket;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.http.HttpStatus.CONFLICT;

/** 管理工单查询、创建、指派、状态流转和处理历史。网页和工具使用后端确认的用户 ID，逐项校验操作和数据范围。 */
@Service
@RequiredArgsConstructor
public class TicketService {
    private static final int DEFAULT_SEARCH_LIMIT = 10;
    private static final int MAX_SEARCH_LIMIT = 50;
    private static final Set<String> SUPPORTED_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");

    private final TicketMapper ticketMapper;
    private final AuditLogService auditLogService;
    private final UserMapper userMapper;
    private final TicketEventMapper events;

    /**
     * 根据当前有效授权生成工单工具列表，供模型绑定和写操作确认前预检。
     * @param userId 后端核实的运行发起人
     * @param ticketId 预检修改权限时的工单 ID，查询一般操作权限时为空
     * @return 可用工具名，不包含角色、部门或工单数据
     */
    public List<String> availableTools(Long userId, Long ticketId) {
        List<String> permissions = userMapper.findPermissionCodes(userId);
        List<String> tools = new ArrayList<>();
        if (permissions.contains("ticket:read")) {
            tools.add("search_tickets");
            // 修改与实际写入一样要求可读、可改。不存在和无权查看的工单结果相同。
            if (permissions.contains("ticket:change_status")
                    && (ticketId == null || ticketMapper.canChangeStatus(userId, ticketId))) {
                tools.add("update_ticket_status");
            }
        }
        if (permissions.contains("ticket:create")) {
            tools.add("create_ticket");
        }
        return tools;
    }

    /**
     * 检查本次操作的权限码。具体工单是否属于授权范围，由 Mapper 在读取和写入时判断。
     * @param userId 后端从登录会话或运行记录确认的用户 ID
     * @param permissions 本次操作需要同时具备的权限码
     * @return 无，缺少权限时抛出异常
     */
    void requirePermission(Long userId, String... permissions) {
        if (userId == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "登录已过期，请重新登录");
        }
        if (!userMapper.findPermissionCodes(userId).containsAll(List.of(permissions))) {
            throw new ResponseStatusException(FORBIDDEN, "无权执行该工单操作");
        }
    }

    /**
     * 在可读范围内列出或筛选工单。
     * @param userId 后端从登录会话或运行记录确认的用户 ID
     * @param id 可选工单 ID
     * @param keyword 标题或描述关键词
     * @param status 状态
     * @param priority 优先级
     * @return 可见工单和每张工单的修改权限
     */
    public List<TicketView> list(Long userId, Long id, String keyword, String status, String priority) {
        requirePermission(userId, "ticket:read");
        return ticketMapper.findVisible(userId, id, normalizeKeyword(keyword),
                normalizeStatus(status), normalizePriority(priority), null);
    }

    /**
     * 按 ID 获取一张可见工单，范围外和不存在的工单统一返回 404。
     * @param userId 后端从登录会话或运行记录确认的用户 ID
     * @param id 工单 ID
     * @return 当前用户可查看的工单
     */
    public TicketView detail(Long userId, Long id) {
        requirePermission(userId, "ticket:read");
        return visibleTicket(userId, id);
    }

    /**
     * 在推送审批卡片前按发起人 userId 和工单 id 读取当前信息，目标不可见或无修改权时返回空。
     */
    public TicketView approvalTicket(Long userId, Long id) {
        // findVisible 的空编号表示查询列表，必须先拒绝缺失编号，不能误取其他工单。
        if (id == null || id <= 0) {
            return null;
        }
        return ticketMapper.findVisible(userId, id, null, null, null, 1).stream()
                .filter(TicketView::canChangeStatus).findFirst().orElse(null);
    }

    /**
     * 根据当前用户的创建权限列出有效负责部门。
     * @param userId 后端从登录会话或运行记录确认的用户 ID
     * @return 可以选择的部门
     */
    public List<TicketDepartment> createDepartments(Long userId) {
        requirePermission(userId, "ticket:create");
        return ticketMapper.findCreateDepartments(userId);
    }

    /**
     * 用登录身份填写创建人，插入时同时验证负责部门。
     * @param actor 网页或 Agent 的实际操作人
     * @param request 工单内容和可选负责部门
     * @return 新工单 ID
     */
    @Transactional
    public Long create(AuditActor actor, CreateTicketRequest request) {
        Ticket ticket;
        try {
            requirePermission(actor.userId(), "ticket:create");
            ticket = buildTicket(request);
            if (ticketMapper.insertForUser(actor.userId(), request.handlingDeptId(), ticket) != 1) {
                throw new ResponseStatusException(FORBIDDEN, "负责部门无效或不在允许的创建范围内");
            }
            events.append(ticket.getId(), actor, "CREATED", null, TicketStatus.OPEN.name());
        } catch (RuntimeException error) {
            auditLogService.recordTicketFailure(actor, "工单创建", null, error);
            throw error;
        }
        // 日志只关联工单编号，标题和描述留在有数据权限控制的工单表中。
        auditLogService.recordTicket(actor, "工单创建", ticket.getId(), null, "SUCCESS", "已创建工单");
        return ticket.getId();
    }

    /**
     * 校验数据范围，在同一事务内更新状态和写入成功记录。
     * @param actor 网页或 Agent 的实际操作人
     * @param id 工单 ID
     * @param request 目标状态和客户端看到的工单版本
     * @return 更新后的可见工单，相同状态直接返回原工单
     */
    @Transactional
    public TicketView updateStatus(AuditActor actor, Long id, UpdateTicketStatusRequest request) {
        return updateStatusWithResult(actor, id, request).ticket();
    }

    /** 区分本次实际修改与原本就是目标状态，二者都能正常返回工单。 */
    public record StatusChange(TicketView ticket, boolean updated) {}

    /**
     * 在同一事务内执行状态流转，按实际写入分支返回结果，不能用请求是否成功推断是否写库。
     * @param actor 实际操作人
     * @param id 目标工单编号
     * @param request 目标状态和已确认的版本
     * @return 工单快照及本次是否变更状态
     */
    @Transactional
    public StatusChange updateStatusWithResult(AuditActor actor, Long id, UpdateTicketStatusRequest request) {
        Long userId = actor.userId();
        try {
            requirePermission(userId, "ticket:read", "ticket:change_status");
            TicketView ticket = visibleTicket(userId, id);
            if (!ticket.canChangeStatus()) {
                throw new ResponseStatusException(FORBIDDEN, "无权修改该工单状态");
            }
            // 网页提交页面版本，Agent 使用后端暂存的审批版本，两条路径都不能跳过校验。
            if (request.version() == null) {
                throw new ResponseStatusException(BAD_REQUEST, "缺少工单版本，请重新获取工单后再操作");
            }
            requireVersion(ticket.version(), request.version());
            TicketStatus current = parseStatus(ticket.status());
            TicketStatus target = parseStatus(request.status());
            if (current == target) {
                auditLogService.recordTicket(actor, "工单状态更新", id, null, "NO_CHANGE", "已是目标状态 " + target);
                return new StatusChange(ticket, false);
            }
            checkTransition(current, target);
            if (ticketMapper.updateVisibleStatus(userId, id, current.name(), target.name(), ticket.version()) != 1) {
                throw new ResponseStatusException(CONFLICT, "工单或权限已变化，请核对最新信息后重试");
            }
            events.append(id, actor, "STATUS_CHANGED", current.name(), target.name());
            auditLogService.recordTicket(actor, "工单状态更新", id, null, "SUCCESS",
                    "工单状态从 %s 更新为 %s".formatted(current, target));
            return new StatusChange(visibleTicket(userId, id), true);
        } catch (RuntimeException error) {
            // 抛回原异常，让业务事务回滚，保留原有的 HTTP 状态码。
            auditLogService.recordTicketFailure(actor, "工单状态更新", id, error);
            throw error;
        }
    }

    /**
     * 只向允许指派该工单的用户提供候选人，避免把整个用户目录暴露给前端。
     * @param userId 当前用户 ID
     * @param id 工单 ID
     * @return 授权范围内可接手的用户
     */
    public List<TicketAssignee> assignees(Long userId, Long id) {
        requireAssignable(userId, id, null);
        return ticketMapper.findAssignees(userId, id);
    }

    /**
     * 首次指定处理人为指派，替换已有处理人为转派。指派不自动改变工单状态。
     * @param actor 后端确认的实际操作人
     * @param id 工单 ID
     * @param assigneeId 目标处理人 ID
     * @param version 提交人看到的版本
     * @return 变更后的工单及当前用户的可用操作
     */
    @Transactional
    public TicketView assign(AuditActor actor, Long id, Long assigneeId, long version) {
        String action = "工单指派";
        try {
            TicketView before = requireAssignable(actor.userId(), id, version);
            boolean transfer = before.assigneeId() != null || (before.assignee() != null && !before.assignee().isBlank());
            if (transfer) {
                action = "工单转派";
            }
            // 相同处理人不重复写入工单和业务历史。
            if (assigneeId.equals(before.assigneeId())) {
                auditLogService.recordTicket(actor, action, id, null, "NO_CHANGE", "处理人未变化");
                return before;
            }
            if (ticketMapper.assign(actor.userId(), before, assigneeId) != 1) {
                // 普通查询可能仍读到事务开始时的快照，仅写入失败时读取最新版本。
                Long latest = ticketMapper.findCurrentVersion(actor.userId(), id);
                if (latest != null) {
                    requireVersion(latest, version);
                }
                throw new ResponseStatusException(FORBIDDEN, "处理人不可选或工单归属已变化，请核对后重试");
            }
            TicketView after = visibleTicket(actor.userId(), id);
            // 工单、业务历史和待发通知一起提交。实际投递失败不会撤销已提交的指派。
            String type = transfer ? "REASSIGNED" : "ASSIGNED";
            events.append(id, actor, type, assignmentLabel(before), assignmentLabel(after));
            events.enqueueAssignment(id, after.version(), type, assigneeId);
            auditLogService.recordTicket(actor, action, id, null, "SUCCESS", "已更新工单处理人");
            return after;
        } catch (RuntimeException error) {
            auditLogService.recordTicketFailure(actor, action, id, error);
            throw error;
        }
    }

    /** 校验工单实际版本 actual 和用户看到的版本 expected，无返回值；过期操作统一返回 409。 */
    private void requireVersion(long actual, long expected) {
        // 先于“状态/处理人未变化”判断，不能把旧页面上的操作当成成功。
        if (actual != expected) {
            throw new ResponseStatusException(CONFLICT, "工单已被修改，请核对最新信息后重新操作");
        }
    }

    /** 按 userId、工单 id 和版本 version 校验指派条件，返回可见工单。仅查看候选人时不传版本。 */
    private TicketView requireAssignable(Long userId, Long id, Long version) {
        requirePermission(userId, "ticket:read", "ticket:assign");
        TicketView ticket = visibleTicket(userId, id);
        if (version != null) {
            requireVersion(ticket.version(), version);
        }
        if (!ticket.canAssign()) {
            throw new ResponseStatusException(FORBIDDEN, "无权指派该工单或当前状态不允许指派");
        }
        return ticket;
    }

    /** 根据工单 ticket 返回当时的处理人及部门快照，后续改名不影响历史记录。 */
    private String assignmentLabel(TicketView ticket) {
        String name = ticket.assigneeLabel();
        if (name == null || name.isBlank()) {
            name = "未指派";
        } else if (ticket.assignee() != null && !name.equals(ticket.assignee())) {
            // 同名员工通过当时的账号区分，后续改名不重写历史。
            name += " (" + ticket.assignee() + ")";
        }
        return name + "（" + (ticket.handlingDeptName() == null ? "无负责部门" : ticket.handlingDeptName()) + "）";
    }

    /** 按用户 userId 对工单 id 的当前查看权限返回业务历史，无权限时不返回事件。 */
    public List<TicketEvent> history(Long userId, Long id) {
        // 先区分可见但没有历史的工单与不存在或不可见的工单。
        detail(userId, id);
        return events.findVisible(userId, id);
    }

    /**
     * 使用同一套范围条件查询单张工单，避免查询详情和更新后返回未授权数据。
     * @param userId 已校验查看权限的用户 ID
     * @param id 工单 ID
     * @return 匹配的工单
     */
    private TicketView visibleTicket(Long userId, Long id) {
        return ticketMapper.findVisible(userId, id, null, null, null, 1).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "工单不存在"));
    }

    /**
     * Agent 搜索复用网页的数据范围，只额外限制条数并保留原工具的返回字段。
     * @param userId 从本次运行记录取得的发起人
     * @param id 可选工单 ID
     * @param keyword 标题或描述关键词
     * @param status 工单状态
     * @param priority 优先级
     * @param limit 结果数量上限
     * @return 可见工单摘要
     */
    public List<TicketResponse> search(Long userId, Long id, String keyword, String status, String priority, Integer limit) {
        requirePermission(userId, "ticket:read");
        return ticketMapper.findVisible(userId, id, normalizeKeyword(keyword),
                        normalizeStatus(status), normalizePriority(priority), normalizeLimit(limit))
                .stream().map(TicketResponse::from).toList();
    }

    /**
     * 组装允许写入的工单字段，不从请求中读取创建人或处理人。
     * @param request 新建工单参数
     * @return 待保存的工单
     */
    private Ticket buildTicket(CreateTicketRequest request) {
        return Ticket.builder().title(request.title()).description(request.description())
                .priority(normalizePriority(request.priority())).build();
    }

    /**
     * 校验业务状态流转规则，非法流转直接拒绝。
     * @param current 当前状态
     * @param target 目标状态
     */
    private void checkTransition(TicketStatus current, TicketStatus target) {
        if (!current.canTransitionTo(target)) {
            throw new ResponseStatusException(BAD_REQUEST, "工单状态不能从 %s 流转到 %s".formatted(current, target));
        }
    }

    private TicketStatus parseStatus(String status) {
        try {
            return TicketStatus.from(status);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(BAD_REQUEST, "不支持的工单状态：" + status);
        }
    }

    /**
     * 归一化关键词，空白字符串不参与查询。
     */
    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.trim();
    }

    /**
     * 校验并归一化工单状态，避免 Agent 工具传入不受支持的状态值。
     */
    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        return parseStatus(status.trim()).name();
    }

    /**
     * 校验并归一化工单优先级，当前允许本项目已使用和预留的优先级枚举。
     */
    private String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) {
            return null;
        }
        String normalized = priority.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_PRIORITIES.contains(normalized)) {
            throw new ResponseStatusException(BAD_REQUEST, "不支持的工单优先级：" + priority);
        }
        return normalized;
    }

    /**
     * 归一化查询数量上限，防止工具一次性拉取过多工单。
     */
    private int normalizeLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_SEARCH_LIMIT;
        }
        return Math.min(limit, MAX_SEARCH_LIMIT);
    }
}
