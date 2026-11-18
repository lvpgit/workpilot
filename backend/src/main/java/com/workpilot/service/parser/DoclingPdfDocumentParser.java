package com.workpilot.service.parser;

import com.workpilot.config.DoclingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * Docling PDF 解析器：通过本地 Docling CLI 将 PDF 转为 Markdown，再映射为现有结构化 block。
 *
 * <p>该解析器默认关闭。启用后会优先处理 PDF；Docling 不可用、超时或未产出有效 Markdown 时，
 * 可按配置回退到 {@link PdfDocumentParser}，让原有 PDFBox + OCR 链路继续工作。</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)  // 优先使用该解析器
public class DoclingPdfDocumentParser implements DocumentParser {
    private static final Pattern MARKDOWN_HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern MARKDOWN_LIST_PATTERN = Pattern.compile("^\\s*(?:[-*+] |\\d+[.)] )(.+)$");
    private static final Pattern MARKDOWN_TABLE_SEPARATOR_PATTERN = Pattern.compile("^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$");
    private static final int MAX_TABLE_CAPTION_CHARS = 120;
    private static final int MAX_LOG_TEXT_CHARS = 1_000;

    private final DoclingProperties properties;
    private final PdfDocumentParser pdfDocumentParser;

    public DoclingPdfDocumentParser(DoclingProperties properties, PdfDocumentParser pdfDocumentParser) {
        this.properties = properties;
        this.pdfDocumentParser = pdfDocumentParser;
    }

    /**
     * 仅在 Docling 显式启用时接管 PDF，关闭时由现有 PDFBox 解析器继续处理。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 当前解析器是否应处理该文件
     */
    @Override
    public boolean supports(String fileName, String mimeType) {
        return properties.enabled() && pdfDocumentParser.supports(fileName, mimeType);
    }

    /**
     * 调用 Docling CLI 生成 Markdown，并将 Markdown 的标题、段落、列表和表格映射为结构化 block。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  PDF 文件字节内容
     * @return PDF 解析后的正文和结构化 block
     */
    @Override
    public ParsedDocument parse(String fileName, String mimeType, byte[] content) {
        try {
            log.info(
                    "知识文档解析器命中：parser=DoclingPdfDocumentParser, fileName={}, mimeType={}, pipeline={}, device={}",
                    fileName,
                    mimeType,
                    properties.pipeline(),
                    properties.device()
            );
            String markdown = convertToMarkdown(fileName, content);
            List<ParsedDocumentBlock> blocks = parseMarkdown(markdown);
            String contentText = buildContentText(blocks);
            if (contentText.isBlank()) {
                throw new IOException("Docling 未产出可检索文本");
            }
            log.info("Docling PDF 解析完成，fileName={}，markdownChars={}，blocks={}", fileName, markdown.length(), blocks.size());
            return new ParsedDocument("PDF", contentText, blocks);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return fallbackOrThrow(fileName, mimeType, content, error);
        } catch (IOException | RuntimeException error) {
            return fallbackOrThrow(fileName, mimeType, content, error);
        }
    }

    /**
     * 将 PDF 写入隔离临时目录，执行 Docling CLI，并读取生成的 Markdown 文件。
     *
     * @param fileName 原始文件名，用于生成可读的调试 Markdown 文件名
     * @param content  PDF 文件字节内容
     * @return Docling 输出的 Markdown 文本
     * @throws IOException          文件读写、CLI 执行或输出缺失时抛出
     * @throws InterruptedException 等待 Docling 进程时线程被中断时抛出
     */
    private String convertToMarkdown(String fileName, byte[] content) throws IOException, InterruptedException {
        if (content == null || content.length == 0) {
            throw new IOException("PDF 文件内容为空");
        }

        Path tempDirectory = Files.createTempDirectory("workpilot-docling-");
        try {
            Path sourceFile = tempDirectory.resolve("source.pdf");
            Path outputDirectory = tempDirectory.resolve("output");
            Path stdoutFile = tempDirectory.resolve("docling-stdout.log");
            Path stderrFile = tempDirectory.resolve("docling-stderr.log");
            Files.write(sourceFile, content);
            Files.createDirectories(outputDirectory);

            List<String> command = buildCommand(sourceFile, outputDirectory);
            long startNanos = System.nanoTime();
            Process process = new ProcessBuilder(command)
                    .redirectOutput(stdoutFile.toFile())
                    .redirectError(stderrFile.toFile())
                    .start();
            boolean finished = process.waitFor(properties.timeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("Docling 执行超时，timeoutSeconds=" + properties.timeoutSeconds());
            }

            String stderr = readTextIfExists(stderrFile);
            if (!stderr.isBlank()) {
                log.info("Docling 命令诊断输出：\n{}", previewForLog(stderr));
            }
            if (process.exitValue() != 0) {
                throw new IOException("Docling 命令执行失败，exitCode=" + process.exitValue() + "，stderr=" + previewForLog(stderr));
            }

            Path markdownFile = findMarkdownOutput(outputDirectory);
            String markdown = Files.readString(markdownFile, StandardCharsets.UTF_8).trim();
            persistMarkdown(fileName, markdown);
            log.info(
                    "Docling CLI 执行成功，耗时Ms={}，outputFile={}，markdownChars={}",
                    elapsedMillis(startNanos),
                    markdownFile.getFileName(),
                    markdown.length()
            );
            return markdown;
        } finally {
            deleteTempDirectory(tempDirectory);
        }
    }

    /**
     * 将 Docling 原始 Markdown 输出保留到开发调试目录，方便人工核对版面转换和 chunk 结果。
     *
     * <p>该文件不参与后续索引；关闭 keep-markdown 后不会产生调试产物。</p>
     *
     * @param fileName 原始 PDF 文件名
     * @param markdown Docling 输出 Markdown
     */
    private void persistMarkdown(String fileName, String markdown) {
        if (!properties.keepMarkdown()) {
            return;
        }
        try {
            Path outputDirectory = Path.of(properties.markdownOutputDir()).toAbsolutePath().normalize();
            Files.createDirectories(outputDirectory);
            Path outputFile = outputDirectory.resolve(safeMarkdownFileName(fileName));
            Files.writeString(outputFile, markdown == null ? "" : markdown, StandardCharsets.UTF_8);
            log.info("Docling Markdown 调试文件已保留，fileName={}，path={}", fileName, outputFile);
        } catch (IOException error) {
            log.warn("Docling Markdown 调试文件保存失败，fileName={}，outputDir={}", fileName, properties.markdownOutputDir(), error);
        }
    }

    /**
     * 基于原始文件名生成不会覆盖同名上传文件的 Markdown 调试文件名。
     *
     * @param fileName 原始 PDF 文件名
     * @return 安全且唯一的 Markdown 文件名
     */
    private String safeMarkdownFileName(String fileName) {
        String normalized = fileName == null || fileName.isBlank() ? "document" : fileName;
        normalized = normalized.replace("\\", "/");
        normalized = normalized.substring(normalized.lastIndexOf('/') + 1);
        normalized = normalized.replaceFirst("(?i)\\.pdf$", "");
        normalized = normalized.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (normalized.isBlank()) {
            normalized = "document";
        }
        return normalized + "-" + UUID.randomUUID() + ".md";
    }

    /**
     * 构建 Docling 当前版本的本地转换命令，只请求 Markdown 以便交给现有 block-aware chunker。
     *
     * @param sourceFile      临时 PDF 文件
     * @param outputDirectory Docling 输出目录
     * @return 可直接交给 {@link ProcessBuilder} 的命令参数
     */
    private List<String> buildCommand(Path sourceFile, Path outputDirectory) {
        List<String> command = new ArrayList<>();
        command.add(properties.command());
        command.add("convert");
        command.add(sourceFile.toAbsolutePath().toString());
        command.add("--to");
        command.add("md");
        // PDF 页面图由现有派生图片 + Vision 链路处理，避免将 base64 图片嵌入 Markdown 正文。
        command.add("--image-export-mode");
        command.add("placeholder");
        command.add("--output");
        command.add(outputDirectory.toAbsolutePath().toString());
        command.add("--pipeline");
        command.add(properties.pipeline());
        command.add("--device");
        command.add(properties.device());
        command.add("--document-timeout");
        command.add(String.valueOf(properties.documentTimeoutSeconds()));
        command.add(properties.ocr() ? "--ocr" : "--no-ocr");
        command.add(properties.tables() ? "--tables" : "--no-tables");
        if (!properties.artifactsPath().isBlank()) {
            command.add("--artifacts-path");
            command.add(properties.artifactsPath());
        }
        return command;
    }

    /**
     * 在 Docling 输出目录中查找 Markdown 产物，兼容不同版本可能采用的文件命名方式。
     *
     * @param outputDirectory Docling 输出目录
     * @return Markdown 输出文件
     * @throws IOException 未找到 Markdown 文件时抛出
     */
    private Path findMarkdownOutput(Path outputDirectory) throws IOException {
        try (Stream<Path> paths = Files.walk(outputDirectory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase().endsWith(".md"))
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new IOException("Docling 未生成 Markdown 输出文件"));
        }
    }

    /**
     * 将 Docling Markdown 转换为现有统一 block 模型，并保留标题路径和解析来源 metadata。
     *
     * @param markdown Docling 输出 Markdown
     * @return 可供 block-aware chunker 消费的结构化 block
     */
    private List<ParsedDocumentBlock> parseMarkdown(String markdown) {
        List<ParsedDocumentBlock> blocks = new ArrayList<>();
        List<String> headingStack = new ArrayList<>();
        StringBuilder paragraph = new StringBuilder();
        StringBuilder table = new StringBuilder();

        for (String line : markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            Matcher headingMatcher = MARKDOWN_HEADING_PATTERN.matcher(line);
            if (headingMatcher.matches() && isUsableHeading(headingMatcher.group(2))) {
                flushTable(blocks, table, headingStack);
                flushParagraph(blocks, paragraph, headingStack);
                int level = headingMatcher.group(1).length();
                String heading = headingMatcher.group(2).trim();
                updateHeadingStack(headingStack, level, heading);
                blocks.add(createBlock(ParsedDocumentBlockType.HEADING, heading, level, headingPath(headingStack)));
                continue;
            }

            if (headingMatcher.matches()) {
                String headingLikeText = headingMatcher.group(2).trim();
                if (!isIgnorableLayoutArtifact(headingLikeText)) {
                    appendLine(paragraph, headingLikeText);
                }
                continue;
            }

            if (isMarkdownTableLine(line)) {
                flushParagraph(blocks, paragraph, headingStack);
                if (!MARKDOWN_TABLE_SEPARATOR_PATTERN.matcher(line).matches()) {
                    appendLine(table, line.trim());
                }
                continue;
            }

            flushTable(blocks, table, headingStack);
            Matcher listMatcher = MARKDOWN_LIST_PATTERN.matcher(line);
            if (listMatcher.matches()) {
                // 连续列表与相邻说明文字保留在同一段落 block，避免每个条目单独成为很短的知识片段。
                appendLine(paragraph, "- " + listMatcher.group(1).trim());
                continue;
            }

            if (line.isBlank()) {
                flushParagraph(blocks, paragraph, headingStack);
                continue;
            }
            if (isIgnorableLayoutArtifact(line)) {
                continue;
            }
            appendLine(paragraph, line.trim());
        }

        flushTable(blocks, table, headingStack);
        flushParagraph(blocks, paragraph, headingStack);
        return blocks;
    }

    /**
     * 判断一行 Markdown 是否属于表格，要求至少存在两列分隔符以减少普通文本误判。
     *
     * @param line 当前 Markdown 行
     * @return 是否为表格行
     */
    private boolean isMarkdownTableLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        long separatorCount = line.chars().filter(character -> character == '|').count();
        return separatorCount >= 2;
    }

    /**
     * 判断 Docling 标记的 Markdown 标题是否具备可作为章节边界的基本语义。
     *
     * <p>PDF 版面识别有时会把公式、不完整括号或单字页眉误标为标题；这些内容若直接切段，
     * 会制造无意义的短 chunk，因此降级为正文或忽略。</p>
     *
     * @param headingText Docling 输出的标题文本
     * @return 是否保留为标题 block
     */
    private boolean isUsableHeading(String headingText) {
        if (headingText == null || headingText.isBlank() || isIgnorableLayoutArtifact(headingText)) {
            return false;
        }
        String compact = headingText.replaceAll("[\\s]", "");
        if (compact.length() < 2 || compact.matches("^[（）()【】\\[\\]{}]+$")) {
            return false;
        }
        // 当前制度类 PDF 中“得分 = 公式”被 Docling 误识别为标题，等号是稳定且低风险的降级信号。
        return !compact.contains("=");
    }

    /**
     * 判断文本是否是 PDF 表格跨页或版面切分留下的孤立残片。
     *
     * @param text 待判断文本
     * @return 属于无语义残片时返回 true
     */
    private boolean isIgnorableLayoutArtifact(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        String compact = text.replaceAll("[\\s\\p{P}\\p{S}]", "");
        return compact.isEmpty() || "序".equals(compact) || "备".equals(compact);
    }

    /**
     * 将暂存的普通段落写为 PARAGRAPH block。
     *
     * @param blocks       输出 block 列表
     * @param paragraph    暂存段落文本
     * @param headingStack 当前标题栈
     */
    private void flushParagraph(List<ParsedDocumentBlock> blocks, StringBuilder paragraph, List<String> headingStack) {
        String text = paragraph.toString().trim();
        if (!text.isBlank()) {
            blocks.add(createBlock(ParsedDocumentBlockType.PARAGRAPH, text, null, headingPath(headingStack)));
        }
        paragraph.setLength(0);
    }

    /**
     * 将暂存的 Markdown 表格写为 TABLE block，避免表格行被当作普通段落与上下文混切。
     *
     * @param blocks       输出 block 列表
     * @param table        暂存表格文本
     * @param headingStack 当前标题栈
     */
    private void flushTable(List<ParsedDocumentBlock> blocks, StringBuilder table, List<String> headingStack) {
        String text = table.toString().trim();
        if (!text.isBlank()) {
            blocks.add(createBlock(
                    ParsedDocumentBlockType.TABLE,
                    mergeShortCaptionIntoTable(blocks, text, headingPath(headingStack)),
                    null,
                    headingPath(headingStack)
            ));
        }
        table.setLength(0);
    }

    /**
     * 将表格前同一章节内的短段落合并为表题，避免“表 1 ...”单独成为极短 chunk。
     *
     * @param blocks      已输出的 block 列表
     * @param tableText   当前 Markdown 表格文本
     * @param headingPath 当前标题路径
     * @return 合并表题后的表格文本
     */
    private String mergeShortCaptionIntoTable(List<ParsedDocumentBlock> blocks, String tableText, String headingPath) {
        if (blocks.isEmpty()) {
            return tableText;
        }
        ParsedDocumentBlock previous = blocks.get(blocks.size() - 1);
        if (previous.type() != ParsedDocumentBlockType.PARAGRAPH
                || previous.text().length() > MAX_TABLE_CAPTION_CHARS
                || !sameText(previous.headingPath(), headingPath)) {
            return tableText;
        }
        blocks.remove(blocks.size() - 1);
        return previous.text().trim() + "\n" + tableText;
    }

    /**
     * 追加一行文本，保留 Markdown 原始换行关系。
     *
     * @param builder 目标文本缓冲区
     * @param line    待追加行
     */
    private void appendLine(StringBuilder builder, String line) {
        if (!builder.isEmpty()) {
            builder.append('\n');
        }
        builder.append(line);
    }

    /**
     * 按标题层级更新当前标题栈。
     *
     * @param headingStack 标题栈
     * @param level        当前标题层级
     * @param heading      标题文本
     */
    private void updateHeadingStack(List<String> headingStack, int level, String heading) {
        while (headingStack.size() >= level) {
            headingStack.remove(headingStack.size() - 1);
        }
        headingStack.add(heading);
    }

    /**
     * 将当前标题栈转为下游 chunker 使用的标题路径。
     *
     * @param headingStack 标题栈
     * @return 标题路径；没有标题上下文时返回 null
     */
    private String headingPath(List<String> headingStack) {
        return headingStack.isEmpty() ? null : String.join(" > ", headingStack);
    }

    /**
     * 比较两个可空文本是否一致，用于判断短表题是否仍属于当前章节。
     *
     * @param first  第一个文本
     * @param second 第二个文本
     * @return 两者均为空或内容相同返回 true
     */
    private boolean sameText(String first, String second) {
        return first == null ? second == null : first.equals(second);
    }

    /**
     * 创建携带 Docling 来源信息的统一 block。
     *
     * @param type         block 类型
     * @param text         block 文本
     * @param headingLevel 标题层级；非标题可为空
     * @param headingPath  当前标题路径
     * @return 结构化 block
     */
    private ParsedDocumentBlock createBlock(ParsedDocumentBlockType type, String text, Integer headingLevel, String headingPath) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("parser", "docling");
        metadata.put("source", "docling_markdown");
        metadata.put("pipeline", properties.pipeline());
        return new ParsedDocumentBlock(
                type,
                text,
                null,
                null,
                null,
                null,
                headingLevel,
                headingPath,
                null,
                "application/pdf",
                metadata
        );
    }

    /**
     * 将结构化 block 组合为可检索正文；表格只保留一次，避免后续 chunker 重复索引表格行。
     *
     * @param blocks 结构化解析块
     * @return 可检索正文
     */
    private String buildContentText(List<ParsedDocumentBlock> blocks) {
        StringBuilder builder = new StringBuilder();
        for (ParsedDocumentBlock block : blocks) {
            if (block.text() == null || block.text().isBlank()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append("\n\n");
            }
            builder.append(block.text());
        }
        return builder.toString();
    }

    /**
     * Docling 解析失败时根据配置回退到 PDFBox，或将失败原因返回给调用方。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  PDF 字节内容
     * @param error    Docling 失败原因
     * @return PDFBox 回退解析结果
     */
    private ParsedDocument fallbackOrThrow(String fileName, String mimeType, byte[] content, Exception error) {
        if (properties.fallbackToPdfBox()) {
            log.warn(
                    "Docling PDF 解析失败，回退 PDFBox 解析器，fileName={}，异常类型={}，原因={}",
                    fileName,
                    error.getClass().getSimpleName(),
                    error.getMessage()
            );
            return pdfDocumentParser.parse(fileName, mimeType, content);
        }
        throw new ResponseStatusException(BAD_REQUEST, "Docling PDF 文档解析失败", error);
    }

    /**
     * 读取命令输出文件；文件不存在时返回空文本。
     *
     * @param file 待读取文件
     * @return UTF-8 文本或空字符串
     * @throws IOException 文件存在但读取失败时抛出
     */
    private String readTextIfExists(Path file) throws IOException {
        return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8).trim() : "";
    }

    /**
     * 截断命令诊断日志，避免超长模型日志刷屏。
     *
     * @param text 原始日志文本
     * @return 适合应用日志输出的预览文本
     */
    private String previewForLog(String text) {
        if (text == null || text.length() <= MAX_LOG_TEXT_CHARS) {
            return text == null ? "" : text;
        }
        return text.substring(0, MAX_LOG_TEXT_CHARS) + "...";
    }

    /**
     * 计算从任务开始到当前的耗时毫秒。
     *
     * @param startNanos 开始时间的纳秒值
     * @return 已耗时毫秒
     */
    private long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /**
     * 递归删除本次 Docling 临时目录，清理失败仅记录告警，不影响主上传流程。
     *
     * @param directory 临时目录
     */
    private void deleteTempDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException error) {
                    log.warn("Docling 临时文件删除失败，path={}", path, error);
                }
            });
        } catch (IOException error) {
            log.warn("Docling 临时目录清理失败，directory={}", directory, error);
        }
    }
}
