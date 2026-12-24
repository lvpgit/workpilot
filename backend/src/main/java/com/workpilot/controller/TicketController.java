package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RoleInterceptor;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.TicketService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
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
     * @param session 当前会话
     * @param request 工单内容和负责部门
     * @return 新工单 ID
     */
    @PostMapping
    public ApiResponse<Map<String, Long>> create(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @Valid @RequestBody CreateTicketRequest request
    ) {
        return ApiResponse.ok(Map.of("id", ticketService.create(AuditActor.web(session), request)));
    }

    /**
     * 修改当前用户处理范围内的工单状态。
     * @param session 当前会话
     * @param id 工单 ID
     * @param request 目标状态
     * @return 更新后的工单
     */
    @PatchMapping("/{id}/status")
    public ApiResponse<TicketView> updateStatus(
            @RequestAttribute(value = RoleInterceptor.CURRENT_SESSION_ATTRIBUTE, required = false) AuthSession session,
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketStatusRequest request
    ) {
        return ApiResponse.ok(ticketService.updateStatus(AuditActor.web(session), id, request));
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
