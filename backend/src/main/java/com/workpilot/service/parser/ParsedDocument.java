package com.workpilot.service.parser;

import java.util.List;

/**
 * 文档解析后的统一结果，供知识库上传流程继续执行切片和索引。
 *
 * @param contentType 业务侧文档类型，例如 TEXT、MARKDOWN、PDF、DOCX、XLSX、IMAGE
 * @param contentText 从原文件中提取出的可检索文本
 * @param blocks      从原文件中提取出的结构化内容块
 */
public record ParsedDocument(String contentType, String contentText, List<ParsedDocumentBlock> blocks) {
    public ParsedDocument {
        contentType = contentType == null ? "UNKNOWN" : contentType;
        contentText = contentText == null ? "" : contentText;
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
    }

    /**
     * 兼容只返回纯文本的解析器，自动生成空结构块列表。
     *
     * @param contentType 业务侧文档类型
     * @param contentText 可检索文本
     */
    public ParsedDocument(String contentType, String contentText) {
        this(contentType, contentText, List.of());
    }
}