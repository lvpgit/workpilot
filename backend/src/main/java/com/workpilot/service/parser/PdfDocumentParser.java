package com.workpilot.service.parser;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * 解析 PDF 文档中的文本内容，适用于文本型 PDF；扫描图片型 PDF 后续再接 OCR。
 */
@Slf4j
@Component
public class PdfDocumentParser implements DocumentParser {
    /**
     * 判断文件是否为 PDF 文档。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持当前 PDF 文件
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        String lowerName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return lowerName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(mimeType);
    }

    /**
     * 使用 PDFBox 按页提取 PDF 文本，并输出 PAGE 结构块。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return PDF 解析后的正文和页面块
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        log.info("知识文档解析器命中：parser=PdfDocumentParser, fileName={}, mimeType={}", fileName, mimeType);
        try (PDDocument document = PDDocument.load(content)) {
            List<ParsedDocumentBlock> blocks = extractPageBlocks(document);
            return new ParsedDocument("PDF", buildContentText(blocks), blocks);
        } catch (IOException e) {
            throw new ResponseStatusException(BAD_REQUEST, "PDF 文档解析失败，请确认文件未损坏且不是加密文档", e);
        }
    }

    /**
     * 按页提取 PDF 文本，保留页码信息供后续引用定位。
     *
     * @param document PDFBox 文档对象
     * @return 页面结构块列表
     * @throws IOException PDF 文本提取失败时抛出
     */
    private List<ParsedDocumentBlock> extractPageBlocks(PDDocument document) throws IOException {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        int pageCount = document.getNumberOfPages();
        for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(pageNumber);
            stripper.setEndPage(pageNumber);
            String pageText = stripper.getText(document).trim();
            if (!pageText.isBlank()) {
                blocks.add(ParsedDocumentBlock.pageBlock(pageNumber, pageText));
            }
        }
        return blocks;
    }

    /**
     * 将页面块转换为现有 chunker 可消费的纯文本，并插入页码标记。
     *
     * @param blocks 页面结构块列表
     * @return 带页码标记的正文
     */
    private String buildContentText(List<ParsedDocumentBlock> blocks) {
        StringBuilder builder = new StringBuilder();
        for (ParsedDocumentBlock block : blocks) {
            if (!builder.isEmpty()) {
                builder.append("\n\n");
            }
            builder.append("第 ").append(block.pageNumber()).append(" 页\n").append(block.text());
        }
        return builder.toString();
    }
}