package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.AssignTicketRequest;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketAssignee;
import com.workpilot.pojo.vo.TicketEvent;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.TicketService;
import com.workpilot.service.impl.TicketWriteService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 网页工单入口。用户身份只取自拦截器，具体操作和数据范围由 TicketService 校验。 */
@RestController
@RequestMapping("/tickets")
@RequiredArgsConstructor
public class TicketController {
    private final TicketService ticketService;
    private final TicketWriteService writes;

    /** 根据当前会话 session 和工单 id 返回有权选择的接手人。 */
    @GetMapping("/{id}/assignees")
    public ApiResponse<List<TicketAssignee>> assignees(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @PathVariable Long id
    ) {
        return ApiResponse.ok(ticketService.assignees(userId(session), id));
    }

    /**
     * 指派或转派工单，校验网页看到的版本。
     * @param key 网页为这次提交生成的幂等请求号
     * @param session 拦截器提供的登录会话
     * @param id 工单编号
     * @param request 目标处理人和工单版本
     * @return 更新后的工单
     */
    @PatchMapping("/{id}/assignee")
    public ApiResponse<TicketView> assign(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable Long id, @Valid @RequestBody AssignTicketRequest request
    ) {
        return ApiResponse.ok(writes.assign(AuditActor.web(session), key, id, request));
    }

    /** 根据当前会话 session 和工单 id 返回可见的处理历史。 */
    @GetMapping("/{id}/events")
    public ApiResponse<List<TicketEvent>> events(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @PathVariable Long id
    ) {
        return ApiResponse.ok(ticketService.history(userId(session), id));
    }


    /**
     * 获取当前用户有权查看的工单。
     * @param session 当前会话
     * @param id 工单 ID，可选
     * @param keyword 标题或描述关键词
     * @param status 工单状态
     * @param priority 优先级
     * @return 满足筛选条件的可见工单列表
     */
    @GetMapping
    public ApiResponse<List<TicketView>> list(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @RequestParam(required = false) Long id,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority
    ) {
        return ApiResponse.ok(ticketService.list(userId(session), id, keyword, status, priority));
    }

    /**
     * 查询可见的单张工单。
     * @param session 当前会话
     * @param id 工单 ID
     * @return 工单详情
     */
    @GetMapping("/{id}")
    public ApiResponse<TicketView> detail(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @PathVariable Long id
    ) {
        return ApiResponse.ok(ticketService.detail(userId(session), id));
    }

    /**
     * 获取新建工单时可选的负责部门。
     * @param session 当前会话
     * @return 授权范围内的有效部门
     */
    @GetMapping("/departments")
    public ApiResponse<List<TicketDepartment>> departments(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session
    ) {
        return ApiResponse.ok(ticketService.createDepartments(userId(session)));
    }

    /**
     * 以当前用户的身份创建工单。
     * @param key 网页为这次提交生成的幂等请求号
     * @param session 当前会话
     * @param request 工单内容和负责部门
     * @return 新工单 ID
     */
    @PostMapping
    public ApiResponse<Map<String, Long>> create(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody CreateTicketRequest request
    ) {
        return ApiResponse.ok(Map.of("id", writes.create(AuditActor.web(session), key, request)));
    }

    /**
     * 修改当前用户处理范围内的工单状态。
     * @param key 网页为这次提交生成的幂等请求号
     * @param session 当前会话
     * @param id 工单 ID
     * @param request 目标状态和网页看到的工单版本
     * @return 更新后的工单
     */
    @PatchMapping("/{id}/status")
    public ApiResponse<TicketView> updateStatus(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketStatusRequest request
    ) {
        return ApiResponse.ok(writes.changeStatus(AuditActor.web(session), key, id, request).ticket());
    }

    /**
     * 只信任拦截器写入的身份，缺少会话时由工单服务统一拒绝。
     * @param session 当前请求会话
     * @return 用户 ID 或空值
     */
    private Long userId(AuthSession session) {
        return session == null ? null : session.userId();
    }
}
