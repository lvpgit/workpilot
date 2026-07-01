package com.workpilot.service.parser;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文档解析后的结构化内容块，供后续结构感知切片、引用定位和多模态扩展使用。
 *
 * @param type         内容块类型
 * @param text         当前块提取出的文本；图片等非文本块可为空
 * @param pageNumber   PDF、图片或分页文档中的页码，从 1 开始
 * @param sheetName    表格文件中的 sheet 名称
 * @param rowIndex     表格行号，从 0 开始
 * @param columnIndex  表格列号，从 0 开始
 * @param headingLevel 标题层级，从 1 开始
 * @param headingPath  当前块所属标题路径，例如“权限申请 > 审批流程”
 * @param objectKey    图片、附件或抽取资源在对象存储中的 key
 * @param mimeType     当前块或对象资源的 MIME 类型
 * @param metadata     解析器补充的扩展元数据
 */
public record ParsedDocumentBlock(
        ParsedDocumentBlockType type,
        String text,
        Integer pageNumber,
        String sheetName,
        Integer rowIndex,
        Integer columnIndex,
        Integer headingLevel,
        String headingPath,
        String objectKey,
        String mimeType,
        Map<String, String> metadata
) {
    public ParsedDocumentBlock {
        type = type == null ? ParsedDocumentBlockType.UNKNOWN : type;
        text = text == null ? "" : text;
        metadata = metadata == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(metadata));
    }

    /**
     * 创建普通文本块，适合没有页码、行列等定位信息的段落。
     *
     * @param type 内容块类型
     * @param text 块文本
     * @return 结构化解析块
     */
    public static ParsedDocumentBlock textBlock(ParsedDocumentBlockType type, String text) {
        return new ParsedDocumentBlock(type, text, null, null, null, null, null, null, null, null, Map.of());
    }

    /**
     * 创建带标题路径的文本块，适合 Markdown、DOCX 等具备章节结构的内容。
     *
     * @param type         内容块类型
     * @param text         块文本
     * @param headingLevel 标题层级
     * @param headingPath  当前标题路径
     * @return 结构化解析块
     */
    public static ParsedDocumentBlock headingAwareBlock(
            ParsedDocumentBlockType type,
            String text,
            Integer headingLevel,
            String headingPath
    ) {
        return new ParsedDocumentBlock(type, text, null, null, null, null, headingLevel, headingPath, null, null, Map.of());
    }

    /**
     * 创建 PDF 或分页文档中的页面文本块。
     *
     * @param pageNumber 页码，从 1 开始
     * @param text       页面文本
     * @return 页面解析块
     */
    public static ParsedDocumentBlock pageBlock(int pageNumber, String text) {
        return new ParsedDocumentBlock(ParsedDocumentBlockType.PAGE, text, pageNumber, null, null, null, null, null, null, null, Map.of());
    }

    /**
     * 创建表格单元格块，适合后续 XLSX、CSV、DOCX 表格统一表示。
     *
     * @param text        单元格文本
     * @param sheetName   sheet 名称，可为空
     * @param rowIndex    行号，从 0 开始
     * @param columnIndex 列号，从 0 开始
     * @param metadata    单元格扩展元数据
     * @return 表格单元格解析块
     */
    public static ParsedDocumentBlock tableCellBlock(
            String text,
            String sheetName,
            Integer rowIndex,
            Integer columnIndex,
            Map<String, String> metadata
    ) {
        return new ParsedDocumentBlock(
                ParsedDocumentBlockType.TABLE_CELL,
                text,
                null,
                sheetName,
                rowIndex,
                columnIndex,
                null,
                null,
                null,
                null,
                metadata
        );
    }

    /**
     * 创建图片或其他二进制资源块，后续可用于 OCR、视觉模型和附件引用。
     *
     * @param objectKey 对象存储 key
     * @param mimeType  资源 MIME 类型
     * @param metadata  资源扩展元数据
     * @return 图片或资源解析块
     */
    public static ParsedDocumentBlock imageBlock(String objectKey, String mimeType, Map<String, String> metadata) {
        return new ParsedDocumentBlock(
                ParsedDocumentBlockType.IMAGE,
                "",
                null,
                null,
                null,
                null,
                null,
                null,
                objectKey,
                mimeType,
                metadata
        );
    }
}