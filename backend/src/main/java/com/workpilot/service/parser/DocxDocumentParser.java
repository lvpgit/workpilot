package com.workpilot.service.parser;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.xwpf.usermodel.BodyElementType;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * 解析 DOCX 文档中的正文文本，并尽量保留标题、段落、列表和表格结构。
 */
@Slf4j
@Component
public class DocxDocumentParser implements DocumentParser {
    /**
     * 判断文件是否为 DOCX 文档。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持当前 DOCX 文件
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return lowerName.endsWith(".docx")
                || "application/vnd.openxmlformats-officedocument.wordprocessingml.document".equalsIgnoreCase(mimeType);
    }

    /**
     * 使用 Apache POI 从 DOCX 中提取结构化文本块。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return DOCX 解析后的正文和结构化块
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        log.info("知识文档解析器命中：parser=DocxDocumentParser, fileName={}, mimeType={}", fileName, mimeType);
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(content))) {
            List<ParsedDocumentBlock> blocks = parseBodyElements(document);
            return new ParsedDocument("DOCX", buildContentText(blocks), blocks);
        } catch (IOException e) {
            throw new ResponseStatusException(BAD_REQUEST, "DOCX 文档解析失败，请确认文件未损坏", e);
        }
    }

    /**
     * 解析 DOCX body 元素，按原文顺序输出段落和表格结构块。
     *
     * @param document DOCX 文档对象
     * @return 结构化内容块列表
     */
    private List<ParsedDocumentBlock> parseBodyElements(XWPFDocument document) {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        List<String> headingStack = new ArrayList<>();
        int tableIndex = 0;
        for (IBodyElement element : document.getBodyElements()) {
            if (element.getElementType() == BodyElementType.PARAGRAPH) {
                parseParagraph((XWPFParagraph) element, headingStack, blocks);
                continue;
            }
            if (element.getElementType() == BodyElementType.TABLE) {
                parseTable((XWPFTable) element, tableIndex, blocks);
                tableIndex++;
            }
        }
        return blocks;
    }

    /**
     * 解析 DOCX 段落，识别标题、列表项和普通段落。
     *
     * @param paragraph    DOCX 段落
     * @param headingStack 当前标题栈
     * @param blocks       输出结构块列表
     */
    private void parseParagraph(XWPFParagraph paragraph, List<String> headingStack, List<ParsedDocumentBlock> blocks) {
        String text = paragraph.getText();
        if (text == null || text.isBlank()) {
            return;
        }
        String normalizedText = text.trim();
        Integer headingLevel = resolveHeadingLevel(paragraph);
        if (headingLevel != null) {
            updateHeadingStack(headingStack, headingLevel, normalizedText);
            blocks.add(ParsedDocumentBlock.headingAwareBlock(
                    ParsedDocumentBlockType.HEADING,
                    normalizedText,
                    headingLevel,
                    headingPath(headingStack)
            ));
            return;
        }
        ParsedDocumentBlockType type = paragraph.getNumID() == null ? ParsedDocumentBlockType.PARAGRAPH : ParsedDocumentBlockType.LIST_ITEM;
        blocks.add(ParsedDocumentBlock.headingAwareBlock(type, normalizedText, null, headingPath(headingStack)));
    }

    /**
     * 解析 DOCX 表格，输出表格、行和单元格结构块。
     *
     * @param table      DOCX 表格
     * @param tableIndex 表格序号
     * @param blocks     输出结构块列表
     */
    private void parseTable(XWPFTable table, int tableIndex, List<ParsedDocumentBlock> blocks) {
        List<String> rowTexts = new ArrayList<>();
        List<XWPFTableRow> rows = table.getRows();
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            XWPFTableRow row = rows.get(rowIndex);
            List<String> cellTexts = new ArrayList<>();
            List<XWPFTableCell> cells = row.getTableCells();
            for (int columnIndex = 0; columnIndex < cells.size(); columnIndex++) {
                String cellText = normalizeTableCellText(cells.get(columnIndex).getText());
                cellTexts.add(cellText);
                if (!cellText.isBlank()) {
                    blocks.add(ParsedDocumentBlock.tableCellBlock(
                            cellText,
                            null,
                            rowIndex,
                            columnIndex,
                            tableMetadata(tableIndex, rowIndex, columnIndex)
                    ));
                }
            }
            String rowText = String.join(" | ", cellTexts).trim();
            if (!rowText.isBlank()) {
                rowTexts.add(rowText);
                blocks.add(new ParsedDocumentBlock(
                        ParsedDocumentBlockType.TABLE_ROW,
                        rowText,
                        null,
                        null,
                        rowIndex,
                        null,
                        null,
                        null,
                        null,
                        null,
                        tableMetadata(tableIndex, rowIndex, null)
                ));
            }
        }
        if (!rowTexts.isEmpty()) {
            blocks.add(new ParsedDocumentBlock(
                    ParsedDocumentBlockType.TABLE,
                    String.join("\n", rowTexts),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    Map.of("tableIndex", String.valueOf(tableIndex))
            ));
        }
    }

    /**
     * 识别 DOCX 标题层级，兼容 Heading1、Heading 1、标题 1 和数字样式 ID。
     *
     * @param paragraph DOCX 段落
     * @return 标题层级；非标题返回 null
     */
    private Integer resolveHeadingLevel(XWPFParagraph paragraph) {
        String style = paragraph.getStyle();
        if (style == null || style.isBlank()) {
            return null;
        }
        String normalizedStyle = style.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "").replace("-", "");
        if (normalizedStyle.matches("heading[1-6]")) {
            return Character.getNumericValue(normalizedStyle.charAt(normalizedStyle.length() - 1));
        }
        if (normalizedStyle.matches("标题[1-6]")) {
            return Character.getNumericValue(normalizedStyle.charAt(normalizedStyle.length() - 1));
        }
        if (normalizedStyle.matches("[1-6]")) {
            return Integer.parseInt(normalizedStyle);
        }
        return null;
    }

    /**
     * 根据当前标题层级更新标题栈。
     *
     * @param headingStack 标题栈
     * @param level        标题层级
     * @param headingText  标题文本
     */
    private void updateHeadingStack(List<String> headingStack, int level, String headingText) {
        while (headingStack.size() >= level) {
            headingStack.remove(headingStack.size() - 1);
        }
        headingStack.add(headingText);
    }

    /**
     * 将标题栈转换为标题路径。
     *
     * @param headingStack 标题栈
     * @return 标题路径
     */
    private String headingPath(List<String> headingStack) {
        return headingStack.isEmpty() ? null : String.join(" > ", headingStack);
    }

    /**
     * 标准化 DOCX 表格单元格文本。
     *
     * @param text 原始单元格文本
     * @return 标准化后的单元格文本
     */
    private String normalizeTableCellText(String text) {
        return text == null ? "" : text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').trim();
    }

    /**
     * 构建表格块元数据。
     *
     * @param tableIndex  表格序号
     * @param rowIndex    行号
     * @param columnIndex 列号，可为空
     * @return 表格元数据
     */
    private Map<String, String> tableMetadata(int tableIndex, Integer rowIndex, Integer columnIndex) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("tableIndex", String.valueOf(tableIndex));
        if (rowIndex != null) {
            metadata.put("rowIndex", String.valueOf(rowIndex));
        }
        if (columnIndex != null) {
            metadata.put("columnIndex", String.valueOf(columnIndex));
        }
        return metadata;
    }

    /**
     * 将结构化块转为当前 chunker 可消费的纯文本。
     *
     * @param blocks 结构化内容块
     * @return DOCX 正文文本
     */
    private String buildContentText(List<ParsedDocumentBlock> blocks) {
        StringBuilder builder = new StringBuilder();
        for (ParsedDocumentBlock block : blocks) {
            if (block.text().isBlank()) {
                continue;
            }
            if (block.type() == ParsedDocumentBlockType.TABLE_CELL || block.type() == ParsedDocumentBlockType.TABLE_ROW) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append("\n\n");
            }
            builder.append(block.text());
        }
        return builder.toString();
    }
}