package com.workpilot.module.agent;

import com.workpilot.controller.InternalAgentToolController;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.impl.TicketService;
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
    private final TicketService ticketService = mock(TicketService.class);
    private final ObjectStorageService objectStorageService = mock(ObjectStorageService.class);
    private final InternalAgentToolController controller = new InternalAgentToolController(
            ticketService,
            objectStorageService,
            "token-1"
    );

    @Test
    void searchTicketsRequiresInternalToken() {
        assertThatThrownBy(() -> controller.searchTickets("wrong", "支付", "OPEN", "HIGH", 5,1))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("内部 Agent 工具 token 无效");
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
        when(ticketService.search(1,"支付", "OPEN", "HIGH", 5)).thenReturn(List.of(ticket));

        List<TicketResponse> result = controller.searchTickets("token-1", "支付", "OPEN", "HIGH", 5,1).data();

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().title()).isEqualTo("支付失败");
        verify(ticketService).search(1,"支付", "OPEN", "HIGH", 5);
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
        CreateTicketRequest request = new CreateTicketRequest("支付失败", "支付网关超时", "HIGH");
        when(ticketService.create(request)).thenReturn(9L);

        Long id = controller.createTicket("token-1", request).data().get("id");

        assertThat(id).isEqualTo(9L);
        verify(ticketService).create(request);
    }
}