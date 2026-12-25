package com.workpilot.module.ticket;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.mapper.TicketEventMapper;
import com.workpilot.mapper.TicketMapper;
import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.TicketService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TicketResponseServiceTest {
    private final AuditActor actor = new AuditActor(7L, "alice", null);
    @Mock
    private TicketMapper ticketMapper;

    @Mock
    private TicketEventMapper events;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private UserMapper userMapper;

    @InjectMocks
    private TicketService ticketService;

    /** 仅有修改权却没有读取权时不能进入状态变更流程，也不探测目标工单。 */
    @Test
    void writeGrantWithoutReadDoesNotExposeUpdateTool() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:change_status", "ticket:create"));
        assertThat(ticketService.availableTools(7L, 1L)).containsExactly("create_ticket");
        verifyNoInteractions(ticketMapper);
    }

    /** 缺少会话时拒绝访问，已登录但没有授权时也不能调用工单查询。 */
    @Test
    void webAccessRequiresAnAuthenticatedUserAndCurrentGrants() {
        assertThatThrownBy(() -> ticketService.list(null, null, null, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("401");
        AuthSession session = new AuthSession("s", 7L, "alice", "Alice", 3L, List.of("ADMIN"));
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of());
        assertThatThrownBy(() -> ticketService.detail(session.userId(), 1L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        verifyNoInteractions(ticketMapper, auditLogService);
    }

    /** 即使知道工单 ID，也不能用查看权限执行状态变更。 */
    @Test
    void readGrantDoesNotAllowStatusChanges() {
        AuthSession viewer = new AuthSession("s", 7L, "alice", "Alice", 3L, List.of("VIEWER"));
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read"));
        assertThatThrownBy(() -> ticketService.updateStatus(AuditActor.web(viewer), 1L, new UpdateTicketStatusRequest("CLOSED", 0L)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        verifyNoInteractions(ticketMapper);
        verify(auditLogService).recordTicketFailure(eq(actor), eq("工单状态更新"), eq(1L),
                org.mockito.ArgumentMatchers.any(ResponseStatusException.class));
    }

    @Test
    void updateStatusPersistsValidTransition() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read", "ticket:change_status"));
        when(ticketMapper.findVisible(7L, 1L, null, null, null, 1)).thenReturn(ticket("OPEN"), ticket("IN_PROGRESS"));
        when(ticketMapper.updateVisibleStatus(7L, 1L, "OPEN", "IN_PROGRESS", 0L)).thenReturn(1);

        var result = ticketService.updateStatusWithResult(actor, 1L, new UpdateTicketStatusRequest("IN_PROGRESS", 0L));
        verify(ticketMapper).updateVisibleStatus(7L, 1L, "OPEN", "IN_PROGRESS", 0L);
        verify(events).append(1L, actor, "STATUS_CHANGED", "OPEN", "IN_PROGRESS");
        assertThat(result.updated()).isTrue();
        assertThat(result.ticket().status()).isEqualTo("IN_PROGRESS");
        verify(auditLogService).recordTicket(actor, "工单状态更新", 1L, null,
                "SUCCESS", "工单状态从 OPEN 更新为 IN_PROGRESS");
    }

    /** 已处于目标状态时返回未变更，不能更新版本或追加状态变更事件。无入参和返回值。 */
    @Test
    void sameStatusReturnsNoChange() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read", "ticket:change_status"));
        when(ticketMapper.findVisible(7L, 1L, null, null, null, 1)).thenReturn(ticket("RESOLVED"));

        var result = ticketService.updateStatusWithResult(actor, 1L, new UpdateTicketStatusRequest("RESOLVED", 0L));

        assertThat(result.updated()).isFalse();
        assertThat(result.ticket().version()).isZero();
        verifyNoInteractions(events);
        verify(auditLogService).recordTicket(actor, "工单状态更新", 1L, null, "NO_CHANGE", "已是目标状态 RESOLVED");
    }

    @Test
    void updateStatusRejectsInvalidTransition() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read", "ticket:change_status"));
        when(ticketMapper.findVisible(7L, 1L, null, null, null, 1)).thenReturn(ticket("OPEN"));

        assertThatThrownBy(() -> ticketService.updateStatus(actor, 1L, new UpdateTicketStatusRequest("RESOLVED", 0L)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不能从 OPEN 流转到 RESOLVED");
    }

    /** 网页即使提交原状态也必须提供版本。无入参、无返回值。 */
    @Test
    void webStatusRequiresVersionEvenWhenTargetMatches() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read", "ticket:change_status"));
        when(ticketMapper.findVisible(7L, 1L, null, null, null, 1)).thenReturn(ticket("OPEN"));

        // 缺少版本不能退回到使用后端刚读到的版本，也不能走相同状态的成功分支。
        assertThatThrownBy(() -> ticketService.updateStatus(actor, 1L, new UpdateTicketStatusRequest("OPEN", null)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        verifyNoInteractions(events);
    }

    /** 模拟查询后才发生的指派冲突，返回 409 而不是将其判为候选人无效。无入参、无返回值。 */
    @Test
    void concurrentAssignmentReportsConflictAfterFailedUpdate() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read", "ticket:assign"));
        var original = ticket("OPEN");
        when(ticketMapper.findVisible(7L, 1L, null, null, null, 1)).thenReturn(original);
        // 条件更新未命中，当前读发现别人的写入已提交。
        when(ticketMapper.assign(7L, original.getFirst(), 8L)).thenReturn(0);
        when(ticketMapper.findCurrentVersion(7L, 1L)).thenReturn(1L);

        assertThatThrownBy(() -> ticketService.assign(actor, 1L, 8L, 0L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        verifyNoInteractions(events);
    }

    @Test
    void searchNormalizesFiltersAndClampsLimit() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read"));
        when(ticketMapper.findVisible(7L, null, "支付", "RESOLVED", "HIGH", 50)).thenReturn(ticket("RESOLVED"));

        List<TicketResponse> result = ticketService.search(7L, null, " 支付 ", "resolved", "high", 100);

        assertThat(result).hasSize(1);
        verify(ticketMapper).findVisible(7L, null, "支付", "RESOLVED", "HIGH", 50);
    }

    @Test
    void searchRejectsUnsupportedPriority() {
        when(userMapper.findPermissionCodes(7L)).thenReturn(List.of("ticket:read"));
        assertThatThrownBy(() -> ticketService.search(7L, null, null, null, "P0", 10))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不支持的工单优先级");
    }

    /** 根据给定状态构造当前用户可修改的工单，返回模拟查询结果。 */
    private List<TicketView> ticket(String status) {
        return List.of(new TicketView(1L, "支付失败", "支付网关超时", "HIGH", status, null, null,
                LocalDateTime.now(), LocalDateTime.now(), 3L, "运维部", true, true, null, 0L));
    }
}
