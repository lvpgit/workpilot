package com.workpilot.service.parser;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 解析 CSV 文档，将表头和数据行转换为结构化表格 block。
 */
@Slf4j
@Component
public class CsvDocumentParser implements DocumentParser {
    /**
     * 判断文件是否为 CSV 文档。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持当前 CSV 文件
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return lowerName.endsWith(".csv")
                || "text/csv".equalsIgnoreCase(mimeType)
                || "application/csv".equalsIgnoreCase(mimeType);
    }

    /**
     * 将 CSV 字节内容按 UTF-8 解码并解析为表格行 block。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return CSV 解析后的正文和结构化块
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        log.info("知识文档解析器命中：parser=CsvDocumentParser, fileName={}, mimeType={}", fileName, mimeType);
        String text = new String(content, StandardCharsets.UTF_8);
        List<List<String>> rows = parseCsvRows(text);
        List<ParsedDocumentBlock> blocks = buildBlocks(fileName, rows);
        return new ParsedDocument("CSV", buildContentText(blocks), blocks);
    }

    /**
     * 解析 CSV 文本，支持双引号包裹字段和双引号转义。
     *
     * @param text CSV 原文
     * @return 行列二维数据
     */
    private List<List<String>> parseCsvRows(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder currentCell = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            if (current == '"') {
                if (inQuotes && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    currentCell.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
                continue;
            }
            if (current == ',' && !inQuotes) {
                currentRow.add(normalizeCell(currentCell.toString()));
                currentCell.setLength(0);
                continue;
            }
            if ((current == '\n' || current == '\r') && !inQuotes) {
                currentRow.add(normalizeCell(currentCell.toString()));
                currentCell.setLength(0);
                addRowIfNotBlank(rows, currentRow);
                currentRow = new ArrayList<>();
                if (current == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                continue;
            }
            currentCell.append(current);
        }

        currentRow.add(normalizeCell(currentCell.toString()));
        addRowIfNotBlank(rows, currentRow);
        return rows;
    }

    /**
     * 将 CSV 行转换为标题和表格行 block。
     *
     * @param fileName 原始文件名
     * @param rows     CSV 行数据
     * @return 结构化解析块
     */
    private List<ParsedDocumentBlock> buildBlocks(String fileName, List<List<String>> rows) {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        String sheetName = normalizeSheetName(fileName);
        if (rows.isEmpty()) {
            return blocks;
        }
        blocks.add(ParsedDocumentBlock.headingAwareBlock(ParsedDocumentBlockType.HEADING, sheetName, 1, sheetName));

        List<String> headers = rows.getFirst();
        addRowBlocks(blocks, sheetName, headers, 0, headers, true);
        for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
            addRowBlocks(blocks, sheetName, rows.get(rowIndex), rowIndex, headers, false);
        }
        return blocks;
    }

    /**
     * 为单行数据创建 TABLE_ROW 和 TABLE_CELL block。
     *
     * @param blocks    输出结构块列表
     * @param sheetName sheet 名称
     * @param row       当前行
     * @param rowIndex  当前行号，从 0 开始
     * @param headers   表头行
     * @param headerRow 当前行是否为表头
     */
    private void addRowBlocks(
            List<ParsedDocumentBlock> blocks,
            String sheetName,
            List<String> row,
            int rowIndex,
            List<String> headers,
            boolean headerRow
    ) {
        String rowText = rowText(row, headers, headerRow);
        if (rowText.isBlank()) {
            return;
        }
        blocks.add(new ParsedDocumentBlock(
                ParsedDocumentBlockType.TABLE_ROW,
                rowText,
                null,
                sheetName,
                rowIndex,
                null,
                null,
                sheetName,
                null,
                null,
                rowMetadata(rowIndex, row.size(), headerRow)
        ));

        for (int columnIndex = 0; columnIndex < row.size(); columnIndex++) {
            String cellText = row.get(columnIndex);
            if (cellText.isBlank()) {
                continue;
            }
            blocks.add(ParsedDocumentBlock.tableCellBlock(
                    cellText,
                    sheetName,
                    rowIndex,
                    columnIndex,
                    cellMetadata(headerAt(headers, columnIndex), headerRow)
            ));
        }
    }

    /**
     * 构建行文本，优先使用“列名: 值”的形式增强检索可读性。
     *
     * @param row       当前行
     * @param headers   表头行
     * @param headerRow 当前行是否为表头
     * @return 行文本
     */
    private String rowText(List<String> row, List<String> headers, boolean headerRow) {
        List<String> parts = new ArrayList<>();
        for (int columnIndex = 0; columnIndex < row.size(); columnIndex++) {
            String value = row.get(columnIndex);
            if (value.isBlank()) {
                continue;
            }
            if (headerRow) {
                parts.add(value);
                continue;
            }
            String header = headerAt(headers, columnIndex);
            parts.add(header == null ? value : header + ": " + value);
        }
        return String.join(" | ", parts);
    }

    /**
     * 从表头中读取列名，空列名返回 null。
     *
     * @param headers     表头行
     * @param columnIndex 列号
     * @return 列名
     */
    private String headerAt(List<String> headers, int columnIndex) {
        if (columnIndex >= headers.size()) {
            return null;
        }
        String header = headers.get(columnIndex);
        return header.isBlank() ? null : header;
    }

    /**
     * 将结构化块转为可回退使用的正文文本。
     *
     * @param blocks 结构化解析块
     * @return 正文文本
     */
    private String buildContentText(List<ParsedDocumentBlock> blocks) {
        List<String> lines = new ArrayList<>();
        for (ParsedDocumentBlock block : blocks) {
            if (block.type() == ParsedDocumentBlockType.TABLE_CELL || block.text().isBlank()) {
                continue;
            }
            lines.add(block.text());
        }
        return String.join("\n", lines);
    }

    /**
     * 生成行级 metadata。
     *
     * @param rowIndex  行号
     * @param cellCount 单元格数量
     * @param headerRow 是否表头行
     * @return 行级 metadata
     */
    private Map<String, String> rowMetadata(int rowIndex, int cellCount, boolean headerRow) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("rowNumber", String.valueOf(rowIndex + 1));
        metadata.put("cellCount", String.valueOf(cellCount));
        metadata.put("headerRow", String.valueOf(headerRow));
        return metadata;
    }

    /**
     * 生成单元格 metadata。
     *
     * @param header    当前列表头
     * @param headerRow 是否表头行
     * @return 单元格 metadata
     */
    private Map<String, String> cellMetadata(String header, boolean headerRow) {
        Map<String, String> metadata = new LinkedHashMap<>();
        if (header != null) {
            metadata.put("header", header);
        }
        metadata.put("headerRow", String.valueOf(headerRow));
        return metadata;
    }

    /**
     * 标准化单元格文本。
     *
     * @param text 原始单元格文本
     * @return 标准化后的单元格文本
     */
    private String normalizeCell(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    /**
     * 只保留非空行。
     *
     * @param rows       结果行列表
     * @param currentRow 当前行
     */
    private void addRowIfNotBlank(List<List<String>> rows, List<String> currentRow) {
        boolean hasContent = currentRow.stream().anyMatch(cell -> cell != null && !cell.isBlank());
        if (hasContent) {
            rows.add(List.copyOf(currentRow));
        }
    }

    /**
     * 使用文件名生成 CSV 虚拟 sheet 名称。
     *
     * @param fileName 原始文件名
     * @return sheet 名称
     */
    private String normalizeSheetName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "CSV";
        }
        return fileName;
    }
}
