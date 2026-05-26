package com.workpilot.module.health;

import com.workpilot.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.Map;

@RestController
public class HealthController {
    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        return ApiResponse.ok(Map.of(
                "service", "workpilot-backend",
                "status", "UP",
                "time", OffsetDateTime.now().toString()
        ));
    }
}

