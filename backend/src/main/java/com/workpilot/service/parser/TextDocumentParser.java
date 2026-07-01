package com.workpilot.service.parser;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 解析纯文本和 Markdown 文档，保持原有 .txt / .md 上传能力。
 */
@Slf4j
@Component
public class TextDocumentParser implements DocumentParser {
    /**
     * 判断文件是否为 .txt 或 .md 文本类文档。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持当前文本格式
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        String lowerName = normalizeFileName(fileName);
        return lowerName.endsWith(".txt") || lowerName.endsWith(".md");
    }

    /**
     * 将文本类文件按 UTF-8 解码为正文，并提取 Markdown 标题和段落块。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return 解析后的文本或 Markdown 文档
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        log.info("知识文档解析器命中：parser=TextDocumentParser, fileName={}, mimeType={}", fileName, mimeType);
        String contentType = normalizeFileName(fileName).endsWith(".md") ? "MARKDOWN" : "TEXT";
        String contentText = new String(content, StandardCharsets.UTF_8);
        return new ParsedDocument(contentType, contentText, parseBlocks(contentText));
    }

    /**
     * 将纯文本切成标题和段落结构块，供后续结构感知 chunker 复用。
     *
     * @param text 原始文本
     * @return 结构化文本块
     */
    private List<ParsedDocumentBlock> parseBlocks(String text) {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        List<String> headingStack = new ArrayList<>();
        StringBuilder paragraph = new StringBuilder();

        for (String line : normalizeText(text).split("\\n")) {
            String trimmedLine = line.trim();
            if (trimmedLine.isBlank()) {
                flushParagraph(blocks, paragraph, headingPath(headingStack));
                continue;
            }
            Integer headingLevel = markdownHeadingLevel(trimmedLine);
            if (headingLevel != null) {
                flushParagraph(blocks, paragraph, headingPath(headingStack));
                String headingText = trimmedLine.substring(headingLevel).trim();
                updateHeadingStack(headingStack, headingLevel, headingText);
                blocks.add(ParsedDocumentBlock.headingAwareBlock(
                        ParsedDocumentBlockType.HEADING,
                        headingText,
                        headingLevel,
                        headingPath(headingStack)
                ));
                continue;
            }
            if (!paragraph.isEmpty()) {
                paragraph.append('\n');
            }
            paragraph.append(trimmedLine);
        }
        flushParagraph(blocks, paragraph, headingPath(headingStack));
        return blocks;
    }

    /**
     * 将当前段落缓冲区写入结构块列表，并清空缓冲区。
     *
     * @param blocks      结构块列表
     * @param paragraph   当前段落缓冲区
     * @param headingPath 当前标题路径
     */
    private void flushParagraph(List<ParsedDocumentBlock> blocks, StringBuilder paragraph, String headingPath) {
        if (paragraph.isEmpty()) {
            return;
        }
        blocks.add(ParsedDocumentBlock.headingAwareBlock(
                ParsedDocumentBlockType.PARAGRAPH,
                paragraph.toString(),
                null,
                headingPath
        ));
        paragraph.setLength(0);
    }

    /**
     * 识别 Markdown ATX 标题层级。
     *
     * @param line 当前文本行
     * @return 标题层级；非标题返回 null
     */
    private Integer markdownHeadingLevel(String line) {
        int level = 0;
        while (level < line.length() && line.charAt(level) == '#') {
            level++;
        }
        if (level == 0 || level > 6 || level >= line.length() || line.charAt(level) != ' ') {
            return null;
        }
        return level;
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
     * 将标题栈转换为可展示、可检索的标题路径。
     *
     * @param headingStack 标题栈
     * @return 标题路径
     */
    private String headingPath(List<String> headingStack) {
        return headingStack.isEmpty() ? null : String.join(" > ", headingStack);
    }

    /**
     * 标准化正文换行。
     *
     * @param text 原始文本
     * @return 标准化文本
     */
    private String normalizeText(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * 标准化文件名用于后缀判断。
     *
     * @param fileName 原始文件名
     * @return 小写文件名
     */
    private String normalizeFileName(String fileName) {
        return fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
    }
}