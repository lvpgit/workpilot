package com.workpilot.module.ticket;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class TicketService {
    private final TicketMapper ticketMapper;

    public TicketService(TicketMapper ticketMapper) {
        this.ticketMapper = ticketMapper;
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
        return ticketMapper.findById(id);
    }

    private TicketStatus parseStatus(String status) {
        try {
            return TicketStatus.from(status);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported ticket status: " + status);
        }
    }
}
