package com.workpilot.pojo.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;


@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeDocument {
    private Long id;
    private String title;
    private String category;
    private String contentType;
    private String status;
    private LocalDateTime createdAt;
}

