package com.workpilot.module.ticket;

import java.util.Locale;

public enum TicketStatus {
    OPEN,
    IN_PROGRESS,
    RESOLVED,
    CLOSED;

    public static TicketStatus from(String value) {
        return TicketStatus.valueOf(value.toUpperCase(Locale.ROOT));
    }

    public boolean canTransitionTo(TicketStatus target) {
        return switch (this) {
            case OPEN -> target == IN_PROGRESS || target == CLOSED;
            case IN_PROGRESS -> target == OPEN || target == RESOLVED;
            case RESOLVED -> target == IN_PROGRESS || target == CLOSED;
            case CLOSED -> false;
        };
    }
}
