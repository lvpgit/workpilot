package com.workpilot.module.auth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CurrentUser {
    private Long id;
    private String username;
    private String password;
    private String displayName;
    private String roleCode;
    private LocalDateTime createdAt;
}
