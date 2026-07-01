package com.workpilot.module.knowledge;

import com.workpilot.service.parser.CsvDocumentParser;
import com.workpilot.service.parser.ParsedDocument;
import com.workpilot.service.parser.ParsedDocumentBlock;
import com.workpilot.service.parser.ParsedDocumentBlockType;
import com.workpilot.service.parser.XlsxDocumentParser;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentParserTest {
    @Test
    void csvParserBuildsSheetAndRowBlocks() {
        CsvDocumentParser parser = new CsvDocumentParser();
        byte[] content = "标题,状态,说明\n登录失败,OPEN,用户无法登录\n\"权限,申请\",IN_PROGRESS,\"需要审批\"".getBytes(StandardCharsets.UTF_8);

        ParsedDocument document = parser.parse("tickets.csv", "text/csv", content);

        assertThat(document.contentType()).isEqualTo("CSV");
        assertThat(document.contentText()).contains("tickets.csv", "标题: 登录失败 | 状态: OPEN | 说明: 用户无法登录");
        assertThat(document.blocks()).extracting(ParsedDocumentBlock::type)
                .contains(ParsedDocumentBlockType.HEADING, ParsedDocumentBlockType.TABLE_ROW, ParsedDocumentBlockType.TABLE_CELL);
        ParsedDocumentBlock firstDataRow = document.blocks().stream()
                .filter(block -> block.type() == ParsedDocumentBlockType.TABLE_ROW && Integer.valueOf(1).equals(block.rowIndex()))
                .findFirst()
                .orElseThrow();
        assertThat(firstDataRow.sheetName()).isEqualTo("tickets.csv");
        assertThat(firstDataRow.headingPath()).isEqualTo("tickets.csv");
        assertThat(firstDataRow.metadata()).containsEntry("rowNumber", "2");
        assertThat(firstDataRow.text()).contains("标题: 登录失败", "状态: OPEN", "说明: 用户无法登录");
    }

    @Test
    void xlsxParserBuildsSheetAndRowBlocks() throws Exception {
        XlsxDocumentParser parser = new XlsxDocumentParser();
        byte[] content = buildWorkbookBytes();

        ParsedDocument document = parser.parse("tickets.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", content);

        assertThat(document.contentType()).isEqualTo("XLSX");
        assertThat(document.contentText()).contains("工单", "标题: 登录失败 | 状态: OPEN | 优先级: HIGH");
        ParsedDocumentBlock firstDataRow = document.blocks().stream()
                .filter(block -> block.type() == ParsedDocumentBlockType.TABLE_ROW && Integer.valueOf(1).equals(block.rowIndex()))
                .findFirst()
                .orElseThrow();
        assertThat(firstDataRow.sheetName()).isEqualTo("工单");
        assertThat(firstDataRow.headingPath()).isEqualTo("工单");
        assertThat(firstDataRow.mimeType()).isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(firstDataRow.metadata()).containsEntry("rowNumber", "2");
        assertThat(firstDataRow.text()).contains("标题: 登录失败", "状态: OPEN", "优先级: HIGH");
    }

    /**
     * 构建一个最小 XLSX 文件字节数组，用于验证解析器不依赖磁盘文件。
     *
     * @return XLSX 文件字节数组
     * @throws Exception workbook 写入失败时抛出
     */
    private byte[] buildWorkbookBytes() throws Exception {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("工单");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("标题");
            header.createCell(1).setCellValue("状态");
            header.createCell(2).setCellValue("优先级");

            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("登录失败");
            row.createCell(1).setCellValue("OPEN");
            row.createCell(2).setCellValue("HIGH");

            workbook.write(outputStream);
            return outputStream.toByteArray();
        }
    }
}