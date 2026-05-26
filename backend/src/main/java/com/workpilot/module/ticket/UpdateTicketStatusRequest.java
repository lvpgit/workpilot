package com.workpilot.module.ticket;

import jakarta.validation.constraints.NotBlank;

public record UpdateTicketStatusRequest(
        @NotBlank String status
) {
}
