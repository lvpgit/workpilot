package com.workpilot.module.ticket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TicketServiceTest {
    @Mock
    private TicketMapper ticketMapper;

    @InjectMocks
    private TicketService ticketService;

    @Test
    void updateStatusPersistsValidTransition() {
        Ticket openTicket = ticket("OPEN");
        Ticket updatedTicket = ticket("IN_PROGRESS");
        when(ticketMapper.findById(1L)).thenReturn(openTicket, updatedTicket);

        Ticket result = ticketService.updateStatus(1L, new UpdateTicketStatusRequest("IN_PROGRESS"));

        ArgumentCaptor<String> statusCaptor = ArgumentCaptor.forClass(String.class);
        verify(ticketMapper).updateStatus(org.mockito.ArgumentMatchers.eq(1L), statusCaptor.capture());
        assertThat(statusCaptor.getValue()).isEqualTo("IN_PROGRESS");
        assertThat(result.status()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void updateStatusRejectsInvalidTransition() {
        when(ticketMapper.findById(1L)).thenReturn(ticket("OPEN"));

        assertThatThrownBy(() -> ticketService.updateStatus(1L, new UpdateTicketStatusRequest("RESOLVED")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("cannot transition");
    }

    private Ticket ticket(String status) {
        return new Ticket(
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
}
