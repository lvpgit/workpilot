package com.workpilot.service.parser;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * 文档解析门面，负责为上传文件选择合适的解析器并校验解析结果。
 */
@Service
public class DocumentParserService {
    private final List<DocumentParser> parsers;

    public DocumentParserService(List<DocumentParser> parsers) {
        this.parsers = parsers;
    }

    /**
     * 根据文件名和 MIME 类型选择解析器并提取正文。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return 解析后的业务文档类型、正文和结构化块
     */
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        DocumentParser parser = findParser(fileName, mimeType);
        ParsedDocument parsedDocument = parser.parse(fileName, mimeType, content);
        validateParsedText(parsedDocument);
        return new ParsedDocument(
                parsedDocument.contentType(),
                normalizeText(parsedDocument.contentText()),
                normalizeBlocks(parsedDocument.blocks())
        );
    }

    /**
     * 查找支持当前上传文件的解析器。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 匹配到的解析器
     */
    private DocumentParser findParser(String fileName, String mimeType) {
        return parsers.stream()
                .filter(parser -> parser.supports(fileName, mimeType))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(BAD_REQUEST, "仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv 格式的文档"));
    }

    /**
     * 校验解析后的正文是否可用于知识库索引。
     *
     * @param parsedDocument 解析结果
     */
    private void validateParsedText(ParsedDocument parsedDocument) {
        if (parsedDocument.contentText() == null || parsedDocument.contentText().isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "文档未解析出有效文本，暂不支持纯图片或空文档");
        }
    }

    /**
     * 统一结构化块文本的换行和首尾空白，避免解析器差异扩散到后续 chunker。
     *
     * @param blocks 原始结构化块
     * @return 标准化后的结构化块
     */
    private List<ParsedDocumentBlock> normalizeBlocks(List<ParsedDocumentBlock> blocks) {
        List<ParsedDocumentBlock> normalizedBlocks = new ArrayList<>();
        for (ParsedDocumentBlock block : blocks) {
            normalizedBlocks.add(new ParsedDocumentBlock(
                    block.type(),
                    normalizeText(block.text()),
                    block.pageNumber(),
                    block.sheetName(),
                    block.rowIndex(),
                    block.columnIndex(),
                    block.headingLevel(),
                    block.headingPath(),
                    block.objectKey(),
                    block.mimeType(),
                    block.metadata()
            ));
        }
        return normalizedBlocks;
    }

    /**
     * 统一换行和首尾空白，降低不同解析器输出差异对切片的影响。
     *
     * @param text 原始解析文本
     * @return 标准化后的正文
     */
    private String normalizeText(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').trim();
    }
}