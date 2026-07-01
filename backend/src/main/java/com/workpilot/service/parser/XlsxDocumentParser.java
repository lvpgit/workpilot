package com.workpilot.service.parser;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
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
 * 解析 XLSX 工作簿，将每个 sheet 的表头和数据行转换为结构化表格 block。
 */
@Slf4j
@Component
public class XlsxDocumentParser implements DocumentParser {
    private static final String XLSX_MIME_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    /**
     * 判断文件是否为 XLSX 工作簿。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持当前 XLSX 文件
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return lowerName.endsWith(".xlsx") || XLSX_MIME_TYPE.equalsIgnoreCase(mimeType);
    }

    /**
     * 使用 Apache POI 从 XLSX 中提取 sheet、行和单元格结构。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return XLSX 解析后的正文和结构化块
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        log.info("知识文档解析器命中：parser=XlsxDocumentParser, fileName={}, mimeType={}", fileName, mimeType);
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            DataFormatter formatter = new DataFormatter();
            List<ParsedDocumentBlock> blocks = parseWorkbook(workbook, formatter, evaluator);
            return new ParsedDocument("XLSX", buildContentText(blocks), blocks);
        } catch (IOException | RuntimeException e) {
            throw new ResponseStatusException(BAD_REQUEST, "XLSX 文档解析失败，请确认文件未损坏", e);
        }
    }

    /**
     * 按 workbook 中的 sheet 顺序解析表格行。
     *
     * @param workbook  XLSX 工作簿
     * @param formatter 单元格格式化器
     * @param evaluator 公式求值器
     * @return 结构化内容块列表
     */
    private List<ParsedDocumentBlock> parseWorkbook(Workbook workbook, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        for (int sheetIndex = 0; sheetIndex < workbook.getNumberOfSheets(); sheetIndex++) {
            Sheet sheet = workbook.getSheetAt(sheetIndex);
            List<RowData> rows = parseSheetRows(sheet, formatter, evaluator);
            if (rows.isEmpty()) {
                continue;
            }
            String sheetName = sheet.getSheetName();
            blocks.add(ParsedDocumentBlock.headingAwareBlock(ParsedDocumentBlockType.HEADING, sheetName, 1, sheetName));
            List<String> headers = rows.getFirst().cells();
            for (int rowOrder = 0; rowOrder < rows.size(); rowOrder++) {
                RowData row = rows.get(rowOrder);
                addRowBlocks(blocks, sheetName, row, headers, rowOrder == 0);
            }
        }
        return blocks;
    }

    /**
     * 提取一个 sheet 中的非空行。
     *
     * @param sheet     当前 sheet
     * @param formatter 单元格格式化器
     * @param evaluator 公式求值器
     * @return 非空行数据
     */
    private List<RowData> parseSheetRows(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<RowData> rows = new ArrayList<>();
        for (Row row : sheet) {
            List<String> cells = parseCells(row, formatter, evaluator);
            if (cells.stream().anyMatch(cell -> cell != null && !cell.isBlank())) {
                rows.add(new RowData(row.getRowNum(), cells));
            }
        }
        return rows;
    }

    /**
     * 提取一行中的单元格显示值。
     *
     * @param row       当前行
     * @param formatter 单元格格式化器
     * @param evaluator 公式求值器
     * @return 单元格文本列表
     */
    private List<String> parseCells(Row row, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<String> cells = new ArrayList<>();
        short lastCellNum = row.getLastCellNum();
        if (lastCellNum < 0) {
            return cells;
        }
        for (int columnIndex = 0; columnIndex < lastCellNum; columnIndex++) {
            Cell cell = row.getCell(columnIndex, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
            cells.add(cell == null ? "" : normalizeCell(formatCellValue(cell, formatter, evaluator)));
        }
        return cells;
    }

    /**
     * 格式化单元格值，保留 Excel 中用户可见的文本表达。
     *
     * @param cell      单元格
     * @param formatter 单元格格式化器
     * @param evaluator 公式求值器
     * @return 单元格显示文本
     */
    private String formatCellValue(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        try {
            return formatter.formatCellValue(cell, evaluator);
        } catch (RuntimeException e) {
            return formatter.formatCellValue(cell);
        }
    }

    /**
     * 为单行数据创建 TABLE_ROW 和 TABLE_CELL block。
     *
     * @param blocks    输出结构块列表
     * @param sheetName sheet 名称
     * @param row       当前行数据
     * @param headers   表头行
     * @param headerRow 当前行是否为表头
     */
    private void addRowBlocks(
            List<ParsedDocumentBlock> blocks,
            String sheetName,
            RowData row,
            List<String> headers,
            boolean headerRow
    ) {
        String rowText = rowText(row.cells(), headers, headerRow);
        if (rowText.isBlank()) {
            return;
        }
        blocks.add(new ParsedDocumentBlock(
                ParsedDocumentBlockType.TABLE_ROW,
                rowText,
                null,
                sheetName,
                row.rowIndex(),
                null,
                null,
                sheetName,
                null,
                XLSX_MIME_TYPE,
                rowMetadata(row.rowIndex(), row.cells().size(), headerRow)
        ));

        for (int columnIndex = 0; columnIndex < row.cells().size(); columnIndex++) {
            String cellText = row.cells().get(columnIndex);
            if (cellText.isBlank()) {
                continue;
            }
            blocks.add(ParsedDocumentBlock.tableCellBlock(
                    cellText,
                    sheetName,
                    row.rowIndex(),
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
     * @param rowIndex  Excel 行号，从 0 开始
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
     * XLSX 行数据。
     *
     * @param rowIndex Excel 行号，从 0 开始
     * @param cells    单元格显示文本
     */
    private record RowData(int rowIndex, List<String> cells) {
    }
}
