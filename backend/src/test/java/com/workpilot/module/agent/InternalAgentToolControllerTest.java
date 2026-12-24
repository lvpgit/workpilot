package com.workpilot.module.agent;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.controller.InternalAgentToolController;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.AgentAttachmentImageSearchService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.impl.TicketService;
import com.workpilot.service.impl.AgentToolGrantService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** InternalAgentToolController 单元测试：验证内部 token 鉴权和只读工单查询参数传递。 */
class InternalAgentToolControllerTest {
    private final AgentToolGrantService grants = mock(AgentToolGrantService.class);
    private final TicketService ticketService = mock(TicketService.class);
    private final ObjectStorageService objectStorageService = mock(ObjectStorageService.class);
    private final InternalAgentToolController controller = new InternalAgentToolController(
            ticketService, grants,
            objectStorageService,
            mock(AgentAttachmentImageSearchService.class),
            "token-1"
    );

    /** 权限预检只使用委托中的身份，不接受外部指定用户，不消耗审批许可。 */
    @Test
    void accessChecksServiceAndRunBeforeLookingUpTools() {
        assertThatThrownBy(() -> controller.ticketAccess("wrong", "grant", 9L)).hasMessageContaining("401");
        org.mockito.Mockito.verifyNoInteractions(grants, ticketService);
        when(grants.requireOwner("grant")).thenReturn(7L);
        when(ticketService.availableTools(7L, 9L)).thenReturn(List.of("search_tickets"));
        assertThat(controller.ticketAccess("token-1", "grant", 9L).data()).containsExactly("search_tickets");
        verify(grants).requireOwner("grant");
        org.mockito.Mockito.verifyNoMoreInteractions(grants);
    }

    @Test
    void searchTicketsRequiresInternalToken() {
        assertThatThrownBy(() -> controller.searchTickets("wrong", "scope", "支付", "OPEN", "HIGH", 5, 1L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("内部 Agent 工具 token 无效");
    }

    /** 服务身份正确但缺少运行委托时，不得访问业务服务。 */
    @Test
    void tokenAloneDoesNotGrantSearchAccess() {
        when(grants.requireOwner(null)).thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> controller.searchTickets("token-1", null, null, null, null, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("401");
        org.mockito.Mockito.verifyNoInteractions(ticketService);
    }

    @Test
    void searchTicketsReturnsServiceResult() {
        TicketResponse ticket = new TicketResponse(
                1L,
                "支付失败",
                "支付网关超时",
                "HIGH",
                "OPEN",
                null,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
        when(grants.requireOwner("scope")).thenReturn(7L);
        when(ticketService.search(7L, 1L, "支付", "OPEN", "HIGH", 5)).thenReturn(List.of(ticket));

        List<TicketResponse> result = controller.searchTickets("token-1", "scope", "支付", "OPEN", "HIGH", 5, 1L).data();

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().title()).isEqualTo("支付失败");
        verify(ticketService).search(7L, 1L, "支付", "OPEN", "HIGH", 5);
    }

    @Test
    void downloadAttachmentContentReturnsBytesForAgentAttachment() {
        byte[] content = "image-bytes".getBytes();
        when(objectStorageService.download("agent-attachments/2026-07-01/screen.png")).thenReturn(content);

        ResponseEntity<byte[]> response = controller.downloadAttachmentContent(
                "token-1",
                "agent-attachments/2026-07-01/screen.png",
                "image/png"
        );

        assertThat(response.getBody()).isEqualTo(content);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        verify(objectStorageService).download("agent-attachments/2026-07-01/screen.png");
    }

    @Test
    void downloadAttachmentContentRejectsNonAgentAttachmentKey() {
        assertThatThrownBy(() -> controller.downloadAttachmentContent("token-1", "knowledge-documents/a.pdf", "application/pdf"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("附件 objectKey 不合法");
    }

    @Test
    void createTicketReturnsCreatedId() {
        CreateTicketRequest request = new CreateTicketRequest("支付失败", "支付网关超时", "HIGH", null);
        var actor = new AuditActor(7L, "operator", 12L);
        when(grants.requireCreate("scope", request)).thenReturn(actor);
        when(ticketService.create(actor, request)).thenReturn(9L);

        Long id = controller.createTicket("token-1", "scope", request).data().get("id");

        assertThat(id).isEqualTo(9L);
        verify(ticketService).create(actor, request);
    }
}
