package com.workpilot.module.ticket;

import com.workpilot.mapper.TicketMapper;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.entity.Ticket;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.TicketService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TicketResponseServiceTest {
    @Mock
    private TicketMapper ticketMapper;

    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private TicketService ticketService;

    @Test
    void updateStatusPersistsValidTransition() {
        TicketResponse openTicketResponse = ticket("OPEN");
        TicketResponse updatedTicketResponse = ticket("IN_PROGRESS");
        when(ticketMapper.findById(1L)).thenReturn(openTicketResponse, updatedTicketResponse);

        TicketResponse result = ticketService.updateStatus(1L, new UpdateTicketStatusRequest("IN_PROGRESS"));

        ArgumentCaptor<String> statusCaptor = ArgumentCaptor.forClass(String.class);
        verify(ticketMapper).updateStatus(org.mockito.ArgumentMatchers.eq(1L), statusCaptor.capture());
        assertThat(statusCaptor.getValue()).isEqualTo("IN_PROGRESS");
        assertThat(result.status()).isEqualTo("IN_PROGRESS");
        verify(auditLogService).record(
                eq("工单状态更新"),
                eq("工单"),
                eq("1"),
                eq("工单状态从 OPEN 更新为 IN_PROGRESS")
        );
    }

    @Test
    void updateStatusRejectsInvalidTransition() {
        when(ticketMapper.findById(1L)).thenReturn(ticket("OPEN"));

        assertThatThrownBy(() -> ticketService.updateStatus(1L, new UpdateTicketStatusRequest("RESOLVED")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不能从 OPEN 流转到 RESOLVED");
    }

    @Test
    void searchNormalizesFiltersAndClampsLimit() {
        when(ticketMapper.search(null, "支付", "RESOLVED", "HIGH", 50)).thenReturn(List.of(ticketEntity("RESOLVED")));

        List<TicketResponse> result = ticketService.search(null, " 支付 ", "resolved", "high", 100);

        assertThat(result).hasSize(1);
        verify(ticketMapper).search(null, "支付", "RESOLVED", "HIGH", 50);
    }

    @Test
    void searchRejectsUnsupportedPriority() {
        assertThatThrownBy(() -> ticketService.search(null, null, null, "P0", 10))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不支持的工单优先级");
    }

    private TicketResponse ticket(String status) {
        return new TicketResponse(
                1L,
                "Payment failure rate increased",
                "Agent suggested manual intervention",
                "HIGH",
                status,
                null,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }

    private Ticket ticketEntity(String status) {
        return Ticket.builder()
                .id(1L)
                .title("Payment failure rate increased")
                .description("Agent suggested manual intervention")
                .priority("HIGH")
                .status(status)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
    }
}
