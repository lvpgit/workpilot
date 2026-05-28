package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.vo.TicketResponse;
import com.workpilot.service.impl.TicketService;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/tickets")
public class TicketController {
    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    @GetMapping
    public ApiResponse<List<TicketResponse>> list() {
        return ApiResponse.ok(ticketService.findAll());
    }

    @PostMapping
    @RequireRole({"ADMIN", "OPERATOR"})
    public ApiResponse<Map<String, Long>> create(@Valid @RequestBody CreateTicketRequest request) {
        return ApiResponse.ok(Map.of("id", ticketService.create(request)));
    }

    @PatchMapping("/{id}/status")
    @RequireRole({"ADMIN", "OPERATOR"})
    public ApiResponse<TicketResponse> updateStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketStatusRequest request
    ) {
        return ApiResponse.ok(ticketService.updateStatus(id, request));
    }
}
