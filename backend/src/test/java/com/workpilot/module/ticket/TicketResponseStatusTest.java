package com.workpilot.module.ticket;

import com.workpilot.other.TicketStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TicketResponseStatusTest {
    @Test
    void openCanMoveToInProgressOrClosed() {
        assertThat(TicketStatus.OPEN.canTransitionTo(TicketStatus.IN_PROGRESS)).isTrue();
        assertThat(TicketStatus.OPEN.canTransitionTo(TicketStatus.CLOSED)).isTrue();
        assertThat(TicketStatus.OPEN.canTransitionTo(TicketStatus.RESOLVED)).isFalse();
    }

    @Test
    void closedCannotMoveToAnyStatus() {
        assertThat(TicketStatus.CLOSED.canTransitionTo(TicketStatus.OPEN)).isFalse();
        assertThat(TicketStatus.CLOSED.canTransitionTo(TicketStatus.IN_PROGRESS)).isFalse();
        assertThat(TicketStatus.CLOSED.canTransitionTo(TicketStatus.RESOLVED)).isFalse();
    }
}
