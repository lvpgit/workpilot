package com.workpilot.module.ticket;

public class TicketInsertParam {
    private Long id;
    private final String title;
    private final String description;
    private final String priority;

    public TicketInsertParam(String title, String description, String priority) {
        this.title = title;
        this.description = description;
        this.priority = priority;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getPriority() {
        return priority;
    }
}

