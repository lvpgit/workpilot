package com.workpilot.service.impl;

import com.workpilot.mapper.TicketMapper;
import com.workpilot.other.TicketStatus;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.pojo.entity.Ticket;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class TicketService {
    private static final int DEFAULT_SEARCH_LIMIT = 10;
    private static final int MAX_SEARCH_LIMIT = 50;
    private static final Set<String> SUPPORTED_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");

    private final TicketMapper ticketMapper;
    private final AuditLogService auditLogService;

    public TicketService(TicketMapper ticketMapper, AuditLogService auditLogService) {
        this.ticketMapper = ticketMapper;
        this.auditLogService = auditLogService;
    }

    public List<TicketResponse> findAll() {
        return ticketMapper.findAll();
    }

    /**
     * 按关键词、状态和优先级查询工单，供 Agent 只读工具和后续管理筛选复用。
     */
    public List<TicketResponse> search(Integer id, String keyword, String status, String priority, Integer limit) {
        List<Ticket> tickets = ticketMapper.search(
                id,
                normalizeKeyword(keyword),
                normalizeStatus(status),
                normalizePriority(priority),
                normalizeLimit(limit)
        );
        List<TicketResponse> responses = new ArrayList<>();
        for (Ticket ticket : tickets) {
            responses.add(new TicketResponse(
                            ticket.getId(),
                            ticket.getTitle(),
                            ticket.getDescription(),
                            ticket.getPriority(),
                            ticket.getStatus(),
                            ticket.getAssignee(),
                            ticket.getCreatedAt(),
                            ticket.getUpdatedAt()
                    )
            );
        }

        return responses;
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

    /**
     * 归一化关键词，空白字符串不参与查询。
     */
    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.trim();
    }

    /**
     * 校验并归一化工单状态，避免 Agent 工具传入不受支持的状态值。
     */
    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        return parseStatus(status.trim()).name();
    }

    /**
     * 校验并归一化工单优先级，当前允许本项目已使用和预留的优先级枚举。
     */
    private String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) {
            return null;
        }
        String normalized = priority.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_PRIORITIES.contains(normalized)) {
            throw new ResponseStatusException(BAD_REQUEST, "不支持的工单优先级：" + priority);
        }
        return normalized;
    }

    /**
     * 归一化查询数量上限，防止工具一次性拉取过多工单。
     */
    private int normalizeLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_SEARCH_LIMIT;
        }
        return Math.min(limit, MAX_SEARCH_LIMIT);
    }
}
