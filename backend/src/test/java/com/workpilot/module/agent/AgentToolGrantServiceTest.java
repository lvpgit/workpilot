package com.workpilot.module.agent;

import com.workpilot.pojo.vo.AuditActor;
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

    /** 审批只允许编辑后的目标，不能错用为其他写操作，也不能重复写入。 */
    @Test
    void editBindsTheFinalTicketAndAllowsOnlyOneWrite() {
        var event = draft("update_ticket_status", Map.of("ticket_id", 3, "status", "CLOSED"));
        Map<String, Object> edit = Map.of("type", "edit", "payload", Map.of("ticket_id", 9));
        grants.remember(actor, event);
        String wrong = grants.issue(12L, grants.review(actor, edit));
        assertThatThrownBy(() -> grants.requireChange(wrong, 3L, "CLOSED")).hasMessageContaining("403");
        grants.remember(actor, event);
        String token = grants.issue(12L, grants.review(actor, edit));
        assertThat(grants.requireChange(token, 9L, "CLOSED")).isEqualTo(actor);
        assertThatThrownBy(() -> grants.requireChange(token, 9L, "CLOSED")).hasMessageContaining("403");
        assertThat(grants.requireOwner(token)).isEqualTo(7L);
        verify(audit, times(2)).recordTicket(eq(actor), anyString(), eq(3L), isNull(), eq("WAITING"), anyString());
        verify(audit, times(2)).recordTicket(eq(actor), anyString(), eq(9L), eq("edit"), eq("APPROVED"), anyString());
        verify(audit).recordTicket(eq(actor), anyString(), eq(3L), isNull(), eq("DENIED"), contains("不一致"));
    }

    /** 拒绝、丢失草稿和工具不匹配均不能写；同意时忽略夹带的编辑字段。 */
    @Test
    void createRequiresMatchingApproval() {
        var event = draft("create_ticket", Map.of("title", "申请", "description", "权限", "priority", "high"));
        var request = new CreateTicketRequest("申请", "权限", "HIGH", null);
        grants.remember(actor, event);
        String rejected = grants.issue(12L, grants.review(actor, Map.of("type", "reject")));
        assertThatThrownBy(() -> grants.requireCreate(rejected, request)).hasMessageContaining("403");
        String stale = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThatThrownBy(() -> grants.requireCreate(stale, request)).hasMessageContaining("403");
        grants.remember(actor, event);
        String wrong = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        assertThatThrownBy(() -> grants.requireChange(wrong, 1L, "CLOSED")).hasMessageContaining("403");
        grants.remember(actor, event);
        String approved = grants.issue(12L, grants.review(actor, Map.of("type", "approve", "payload", Map.of("title", "改写"))));
        assertThat(grants.requireCreate(approved, request)).isEqualTo(actor);
        verify(audit).recordTicket(eq(actor), anyString(), isNull(), eq("reject"), eq("CANCELLED"), anyString());
        verify(audit).recordTicket(eq(actor), anyString(), isNull(), eq("approve"), eq("DENIED"), contains("过期"));
        grants.revoke(approved);
        verifyNoInteractions(tickets);
    }

    /** 工具执行前被撤权时标记未执行，不把批准记作成功。无参数和返回值。 */
    @Test
    void approvedButUnusedGrantIsNotASuccessfulWrite() {
        grants.remember(actor, draft("update_ticket_status", Map.of("ticket_id", 5, "status", "CLOSED")));
        String token = grants.issue(12L, grants.review(actor, Map.of("type", "approve")));
        when(tickets.availableTools(7L, 5L)).thenReturn(List.of("search_tickets"));
        grants.revoke(token);
        grants.revoke(token);
        verify(audit).recordTicket(eq(actor), anyString(), eq(5L), isNull(), eq("NOT_EXECUTED"), contains("无此操作权限"));
    }
}
