package com.workpilot.module.agent;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.pojo.vo.TicketView;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.service.impl.AgentClient.AgentStreamHumanInterruptEvent;
import com.workpilot.service.impl.AgentToolGrantService;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.TicketService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 模拟 Redis 的读写和原子取删，验证工单委托的生命周期和审批边界。 */
class AgentToolGrantServiceTest {
    private final Map<String, String> entries = new HashMap<>();
    private final AgentRunMapper runs = mock(AgentRunMapper.class);
    private final AgentToolGrantService grants;
    private final AuditActor actor = new AuditActor(7L, "operator", 12L);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final TicketService tickets = mock(TicketService.class);

    /** 构建可重复使用的本地临时凭据存储，不连接业务 Redis。 */
    @SuppressWarnings("unchecked")
    AgentToolGrantServiceTest() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        doAnswer(call -> entries.put(call.getArgument(0), call.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        when(values.get(anyString())).thenAnswer(call -> entries.get(call.getArgument(0)));
        when(values.getAndDelete(anyString())).thenAnswer(call -> entries.remove(call.getArgument(0)));
        when(runs.findRunningActor(12L)).thenReturn(actor);
        grants = new AgentToolGrantService(redis, runs, new ObjectMapper(), audit, tickets);
    }

    /** 以工具名和待确认字段构建一次中断，返回对应的测试事件。 */
    private AgentStreamHumanInterruptEvent draft(String tool, Map<String, Object> fields) {
        return new AgentStreamHumanInterruptEvent("c", "i", tool, "call", "请确认", fields,
                List.of("approve", "reject", "edit"));
    }

    /** 校验凭据必须属于有效运行，撤销后或仅持有 ID 都不能使用。 */
    @Test
    void onlyLiveGrantsResolveToActiveOwners() {
        assertThatThrownBy(() -> grants.requireOwner(null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> grants.requireOwner("12")).hasMessageContaining("401");
        String token = grants.issue(12L, null);
        assertThat(grants.requireOwner(token)).isEqualTo(7L);
        assertThatThrownBy(() -> grants.requireChange(token, 1L, "CLOSED")).hasMessageContaining("403");
        grants.revoke(token);
        assertThatThrownBy(() -> grants.requireOwner(token)).hasMessageContaining("401");
        assertThatThrownBy(() -> grants.requireOwner(grants.issue(99L, null))).hasMessageContaining("401");
    }

    /** 模拟用户可见的工单 id 和版本 version，无返回值。 */
    private void visibleTicket(long id, long version) {
        // 工单版本来自数据库，不能由工具参数或编辑内容提供。
        var ticket = new TicketView(id, "网络故障", "描述", "HIGH", "OPEN", "operator", "张伟",
                null, null, 1L, "运维部", true, true, 7L, version);
        when(tickets.approvalTicket(7L, id)).thenReturn(ticket);
    }

    /** 同工单编辑可以修改目标状态，但不能修改审批版本，也不能重复执行。无入参和返回值。 */
    @Test
    void editBindsApprovedStatusAndOriginalVersion() {
        visibleTicket(3L, 0L);
        var event = draft("update_ticket_status", Map.of("ticket_id", 3, "status", "CLOSED", "version", 8));
        var snapshot = grants.remember(actor, event, "edit-status");
        assertThat(snapshot.version()).isZero();
        assertThat(snapshot.assignee()).isEqualTo("张伟");

        // 模拟审批期间工单已变化，恢复时仍然使用展示时的版本 0。
        visibleTicket(3L, 9L);
        grants.requireCurrentApproval(12L, snapshot.approvalId());
        var approved = grants.review(actor, Map.of("type", "edit",
                "payload", Map.of("ticket_id", 3, "status", "IN_PROGRESS", "version", 9)));
        String token = grants.issue(12L, approved);
        assertThat(grants.requireChange(token, 3L, "IN_PROGRESS"))
                .isEqualTo(new AgentToolGrantService.VerifiedWrite(actor, 0L, snapshot.approvalId()));
        assertThatThrownBy(() -> grants.requireChange(token, 3L, "IN_PROGRESS")).hasMessageContaining("403");
        verify(tickets).approvalTicket(7L, 3L);
    }

    /** 改工单编号后必须看到并确认新快照，旧卡片不能消费新草稿。无入参和返回值。 */
    @Test
    void newTargetNeedsItsOwnApproval() {
        visibleTicket(3L, 2L);
        visibleTicket(9L, 5L);
        var first = grants.remember(actor, draft("update_ticket_status", Map.of("ticket_id", 3, "status", "CLOSED")), "first-target");
        var redirect = grants.review(actor, Map.of("type", "edit", "payload", Map.of("ticket_id", 9)));
        assertThat(redirect).isNull();
        String unapproved = grants.issue(12L, redirect);
        assertThatThrownBy(() -> grants.requireChange(unapproved, 9L, "CLOSED")).hasMessageContaining("403");

        // 即使运行 ID 没变，旧卡片和缺少编号的请求也不能批准另一张工单。
        var next = grants.remember(actor, draft("update_ticket_status", Map.of("ticket_id", 9, "status", "CLOSED")), "new-target");
        assertThatThrownBy(() -> grants.requireCurrentApproval(12L, first.approvalId())).hasMessageContaining("409");
        assertThatThrownBy(() -> grants.requireCurrentApproval(12L, null)).hasMessageContaining("409");
        grants.requireCurrentApproval(12L, next.approvalId());
        String token = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThat(grants.requireChange(token, 9L, "CLOSED").ticketVersion()).isEqualTo(5L);
    }

    /** 无可见快照、拒绝审批或实际写入与审批目标不符时均不授权。无入参和返回值。 */
    @Test
    void missingSnapshotOrMismatchedWriteIsDenied() {
        var event = draft("update_ticket_status", Map.of("ticket_id", 3, "status", "CLOSED"));
        assertThat(grants.remember(actor, event, "not-visible")).isNull();
        assertThat(grants.review(actor, Map.of("type", "approve"))).isNull();
        visibleTicket(3L, 1L);
        grants.remember(actor, event, "reject-status");
        assertThat(grants.review(actor, Map.of("type", "reject"))).isNull();
        grants.remember(actor, event, "wrong-target");
        String token = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThatThrownBy(() -> grants.requireChange(token, 9L, "CLOSED")).hasMessageContaining("403");
    }

    /** 拒绝、丢失草稿和工具不匹配均不能写；同意时忽略夹带的编辑字段。 */
    @Test
    void createRequiresMatchingApproval() {
        var event = draft("create_ticket", Map.of("title", "申请", "description", "权限", "priority", "high"));
        var request = new CreateTicketRequest("申请", "权限", "HIGH", null);
        grants.remember(actor, event, "reject-create");
        String rejected = grants.issue(12L, grants.review(actor, Map.of("type", "reject")));
        assertThatThrownBy(() -> grants.requireCreate(rejected, request)).hasMessageContaining("403");
        String stale = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThatThrownBy(() -> grants.requireCreate(stale, request)).hasMessageContaining("403");
        grants.remember(actor, event, "wrong-tool");
        String wrong = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThatThrownBy(() -> grants.requireChange(wrong, 1L, "CLOSED")).hasMessageContaining("403");
        grants.remember(actor, event, "approve-create");
        String approved = grants.issue(12L, grants.review(actor, Map.of("type", "approve", "payload", Map.of("title", "改写"))));
        assertThat(grants.requireCreate(approved, request))
                .isEqualTo(new AgentToolGrantService.VerifiedWrite(actor, null, "approve-create"));
        verify(audit).recordTicket(eq(actor), anyString(), isNull(), eq("reject"), eq("CANCELLED"), anyString());
        verify(audit).recordTicket(eq(actor), anyString(), isNull(), eq("approve"), eq("DENIED"), contains("过期"));
        grants.revoke(approved);
        verifyNoInteractions(tickets);
    }

    /** 工具执行前被撤权时标记未执行，不把批准记作成功。无参数和返回值。 */
    @Test
    void approvedButUnusedGrantIsNotASuccessfulWrite() {
        visibleTicket(5L, 1L);
        grants.remember(actor, draft("update_ticket_status", Map.of("ticket_id", 5, "status", "CLOSED")), "unused");
        String token = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        when(tickets.availableTools(7L, 5L)).thenReturn(List.of("search_tickets"));
        grants.revoke(token);
        grants.revoke(token);
        verify(audit).recordTicket(eq(actor), anyString(), eq(5L), isNull(), eq("NOT_EXECUTED"), contains("无此操作权限"));
    }
}
