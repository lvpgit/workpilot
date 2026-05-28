package com.workpilot.service.impl;

import com.workpilot.mapper.TicketMapper;
import com.workpilot.other.TicketStatus;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.pojo.entity.Ticket;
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

    public List<TicketResponse> findAll() {
        return ticketMapper.findAll();
    }

    public Long create(CreateTicketRequest request) {
        Ticket param = Ticket.builder().
                title(request.title()).
                description(request.description())
                .priority(request.priority()).build();

        ticketMapper.insert(param);
        auditLogService.record(
                "工单创建",
                "工单",
                String.valueOf(param.getId()),
                "创建工单：%s".formatted(request.title())
        );
        return param.getId();
    }

    public TicketResponse updateStatus(Long id, UpdateTicketStatusRequest request) {
        TicketResponse ticketResponse = ticketMapper.findById(id);
        if (ticketResponse == null) {
            throw new ResponseStatusException(NOT_FOUND, "工单不存在");
        }

        TicketStatus current = parseStatus(ticketResponse.status());
        TicketStatus target = parseStatus(request.status());

        if (current == target) {
            return ticketResponse;
        }

        if (!current.canTransitionTo(target)) {
            throw new ResponseStatusException(
                    BAD_REQUEST,
                    "工单状态不能从 %s 流转到 %s".formatted(current, target)
            );
        }

        ticketMapper.updateStatus(id, target.name());
        TicketResponse updatedTicketResponse = ticketMapper.findById(id);
        auditLogService.record(
                "工单状态更新",
                "工单",
                String.valueOf(id),
                "工单状态从 %s 更新为 %s".formatted(current, target)
        );
        return updatedTicketResponse;
    }

    private TicketStatus parseStatus(String status) {
        try {
            return TicketStatus.from(status);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(BAD_REQUEST, "不支持的工单状态：" + status);
        }
    }
}
