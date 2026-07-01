package com.workpilot.service.parser;

/**
 * 解析块类型，覆盖文本、文档页、表格、图片、表格文件和演示文稿等常见知识库输入结构。
 */
public enum ParsedDocumentBlockType {
    DOCUMENT,
    PAGE,
    HEADING,
    PARAGRAPH,
    LIST_ITEM,
    TABLE,
    TABLE_ROW,
    TABLE_CELL,
    IMAGE,
    SHEET,
    SLIDE,
    HEADER,
    FOOTER,
    FOOTNOTE,
    PAGE_BREAK,
    UNKNOWN
}