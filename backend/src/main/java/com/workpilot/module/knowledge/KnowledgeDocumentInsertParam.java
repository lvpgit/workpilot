package com.workpilot.module.knowledge;

public class KnowledgeDocumentInsertParam {
    private Long id;
    private final String title;
    private final String category;
    private final String contentType;

    public KnowledgeDocumentInsertParam(String title, String category, String contentType) {
        this.title = title;
        this.category = category;
        this.contentType = contentType;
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

    public String getCategory() {
        return category;
    }

    public String getContentType() {
        return contentType;
    }
}

