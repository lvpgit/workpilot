package com.workpilot.module.audit;

public class AuditLogInsertParam {
    private Long id;
    private final String actor;
    private final String action;
    private final String resourceType;
    private final String resourceId;
    private final String description;

    public AuditLogInsertParam(String actor, String action, String resourceType, String resourceId, String description) {
        this.actor = actor;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.description = description;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getActor() {
        return actor;
    }

    public String getAction() {
        return action;
    }

    public String getResourceType() {
        return resourceType;
    }

    public String getResourceId() {
        return resourceId;
    }

    public String getDescription() {
        return description;
    }
}
