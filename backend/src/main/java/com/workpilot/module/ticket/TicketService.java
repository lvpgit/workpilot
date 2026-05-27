package com.workpilot.module.ticket;

import com.workpilot.module.audit.AuditLogService;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class TicketService {
    private final TicketMapper ticketMapper;
    private final AuditLogService auditLogService;

    public TicketService(TicketMapper ticketMapper, AuditLogService auditLogService) {
        this.ticketMapper = ticketMapper;
        this.auditLogService = auditLogService;
    }

    public List<Ticket> findAll() {
        return ticketMapper.findAll();
    }

    public Long create(CreateTicketRequest request) {
        TicketInsertParam param = new TicketInsertParam(
                request.title(),
                request.description(),
                request.priority()
        );
        ticketMapper.insert(param);
        auditLogService.record(
                "TICKET_CREATED",
                "TICKET",
                String.valueOf(param.getId()),
                "Created ticket: %s".formatted(request.title())
        );
        return param.getId();
    }

    public Ticket updateStatus(Long id, UpdateTicketStatusRequest request) {
        Ticket ticket = ticketMapper.findById(id);
        if (ticket == null) {
            throw new ResponseStatusException(NOT_FOUND, "Ticket not found");
        }

        TicketStatus current = parseStatus(ticket.status());
        TicketStatus target = parseStatus(request.status());

        if (current == target) {
            return ticket;
        }

        if (!current.canTransitionTo(target)) {
            throw new ResponseStatusException(
                    BAD_REQUEST,
                    "Ticket status cannot transition from %s to %s".formatted(current, target)
            );
        }

        ticketMapper.updateStatus(id, target.name());
        Ticket updatedTicket = ticketMapper.findById(id);
        auditLogService.record(
                "TICKET_STATUS_UPDATED",
                "TICKET",
                String.valueOf(id),
                "Ticket status changed from %s to %s".formatted(current, target)
        );
        return updatedTicket;
    }

    private TicketStatus parseStatus(String status) {
        try {
            return TicketStatus.from(status);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported ticket status: " + status);
        }
    }
}
