package com.workpilot.service.parser;

import com.workpilot.config.OcrProperties;
import com.workpilot.service.OcrService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * PDF 文档解析器：按页优先提取文本，低文本页会渲染成图片并复用 OCR，支持文本型、扫描型和混合型 PDF。
 */
@Slf4j
@Component
public class PdfDocumentParser implements DocumentParser {
    private static final String PDF_PAGE_IMAGE_CONTENT_TYPE = "image/png";

    private final OcrService ocrService;
    private final OcrProperties ocrProperties;

    public PdfDocumentParser(OcrService ocrService, OcrProperties ocrProperties) {
        this.ocrService = ocrService;
        this.ocrProperties = ocrProperties;
    }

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
     * 使用 PDFBox 按页解析 PDF；文本足够的页直接提取文本，文本不足的页渲染图片后走 OCR。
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
            List<ParsedDocumentBlock> blocks = extractPageBlocks(document, fileName);
            return new ParsedDocument("PDF", buildContentText(blocks), blocks);
        } catch (IOException e) {
            throw new ResponseStatusException(BAD_REQUEST, "PDF 文档解析失败，请确认文件未损坏且不是加密文档", e);
        }
    }

    /**
     * 按页解析 PDF，分别记录文本页和 OCR 页，保留页码和来源 metadata 供后续 chunk 与排查使用。
     */
    private List<ParsedDocumentBlock> extractPageBlocks(PDDocument document, String fileName) throws IOException {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        PDFRenderer renderer = new PDFRenderer(document);
        int pageCount = document.getNumberOfPages();
        int ocrPageCount = 0;
        for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
            String pageText = extractPageText(document, pageNumber);
            if (isTextPage(pageText)) {
                blocks.add(pageBlock(pageNumber, pageText, "pdf_text", Map.of("charCount", String.valueOf(pageText.length()))));
                continue;
            }

            if (ocrPageCount >= ocrProperties.pdfMaxOcrPages()) {
                log.info(
                        "PDF 低文本页跳过 OCR：达到最大 OCR 页数，fileName={}，pageNumber={}，maxOcrPages={}",
                        fileName,
                        pageNumber,
                        ocrProperties.pdfMaxOcrPages()
                );
                continue;
            }

            ocrPageCount++;
            ParsedDocumentBlock ocrBlock = ocrPage(document, renderer, fileName, pageNumber, pageText);
            if (ocrBlock != null) {
                blocks.add(ocrBlock);
            }
        }
        log.info("PDF 按页解析完成，fileName={}，pageCount={}，blocks={}，ocrPages={}", fileName, pageCount, blocks.size(), ocrPageCount);
        return blocks;
    }

    /**
     * 使用 PDFTextStripper 只提取指定页文本。
     */
    private String extractPageText(PDDocument document, int pageNumber) throws IOException {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        return normalizePageText(stripper.getText(document));
    }

    /**
     * 判断当前页是否已经有足够文本，足够时不再走 OCR，避免正常 PDF 被低质量 OCR 覆盖。
     */
    private boolean isTextPage(String pageText) {
        return pageText.length() >= ocrProperties.pdfPageMinTextChars();
    }

    /**
     * 将低文本 PDF 页渲染成图片并调用 OCR；失败或空结果只跳过该页，不阻断其他页面解析。
     */
    private ParsedDocumentBlock ocrPage(PDDocument document, PDFRenderer renderer, String fileName, int pageNumber, String extractedText) {
        try {
            byte[] imageBytes = renderPageToPng(renderer, pageNumber);
            String pageFileName = safeFileName(fileName) + ".page-" + pageNumber + ".png";
            log.info(
                    "PDF 低文本页触发 OCR，fileName={}，pageNumber={}，extractedChars={}，imageBytes={}，dpi={}",
                    fileName,
                    pageNumber,
                    extractedText.length(),
                    imageBytes.length,
                    ocrProperties.pdfRenderDpi()
            );
            OcrService.OcrResult ocrResult = ocrService.extractText(pageFileName, PDF_PAGE_IMAGE_CONTENT_TYPE, imageBytes);
            if (ocrResult.text().isBlank()) {
                log.info("PDF 页 OCR 未得到有效文本，fileName={}，pageNumber={}，status={}", fileName, pageNumber, ocrResult.status());
                return null;
            }
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("source", "pdf_ocr");
            metadata.put("ocrStatus", ocrResult.status());
            metadata.put("extractedTextChars", String.valueOf(extractedText.length()));
            metadata.put("ocrTextChars", String.valueOf(ocrResult.text().length()));
            metadata.put("renderDpi", String.valueOf(ocrProperties.pdfRenderDpi()));
            return pageBlock(pageNumber, ocrResult.text(), "pdf_ocr", metadata);
        } catch (RuntimeException | IOException error) {
            log.warn("PDF 页 OCR 处理失败，fileName={}，pageNumber={}，异常类型={}", fileName, pageNumber, error.getClass().getSimpleName(), error);
            return null;
        }
    }

    /**
     * 将指定 PDF 页渲染成 PNG 字节，供 OCR 命令行按图片处理。
     */
    private byte[] renderPageToPng(PDFRenderer renderer, int pageNumber) throws IOException {
        BufferedImage image = renderer.renderImageWithDPI(pageNumber - 1, ocrProperties.pdfRenderDpi());
        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", outputStream);
            return outputStream.toByteArray();
        }
    }

    /**
     * 创建带 PDF 页来源 metadata 的 PAGE block。
     */
    private ParsedDocumentBlock pageBlock(int pageNumber, String text, String source, Map<String, String> metadata) {
        Map<String, String> mergedMetadata = new LinkedHashMap<>(metadata == null ? Map.of() : metadata);
        mergedMetadata.putIfAbsent("source", source);
        return new ParsedDocumentBlock(
                ParsedDocumentBlockType.PAGE,
                text,
                pageNumber,
                null,
                null,
                null,
                null,
                null,
                null,
                "application/pdf",
                mergedMetadata
        );
    }

    /**
     * 将页面块转换为现有 chunker 可消费的纯文本，并插入页码标记。
     */
    private String buildContentText(List<ParsedDocumentBlock> blocks) {
        StringBuilder builder = new StringBuilder();
        for (ParsedDocumentBlock block : blocks) {
            if (block.text().isBlank()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append("\n\n");
            }
            builder.append("第 ").append(block.pageNumber()).append(" 页\n").append(block.text());
        }
        return builder.toString();
    }

    /**
     * 标准化 PDF 单页文本，减少换行和空白差异对低文本页判断的影响。
     */
    private String normalizePageText(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[ \t]+", " ")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }

    /**
     * 将原始 PDF 文件名转换为适合派生页图片日志和 OCR 临时文件名的一段文本。
     */
    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "document.pdf";
        }
        String normalized = fileName.replace("\\", "/");
        return normalized.substring(normalized.lastIndexOf('/') + 1)
                .replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}