package com.workpilot.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.service.parser.ParsedDocumentBlock;
import com.workpilot.service.parser.ParsedDocumentBlockType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
public class KnowledgeChunkService {
    private static final int CHUNK_SIZE = 800;
    private static final int CHUNK_OVERLAP = 120;
    private static final Pattern MARKDOWN_HEADING_PATTERN = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern CHINESE_NUMBER_HEADING_PATTERN = Pattern.compile("^([一二三四五六七八九十]+)[、.．]\\s*(\\S.{0,100})$");
    private static final Pattern ARABIC_NUMBER_HEADING_PATTERN = Pattern.compile("^(\\d{1,2})[、.．]\\s*(\\S.{0,100})$");
    private static final Pattern CHAPTER_HEADING_PATTERN = Pattern.compile("^第[一二三四五六七八九十百千万0-9]+[章节篇]\\s*(\\S.{0,100})$");
    private static final Pattern MARKDOWN_TABLE_SEPARATOR_PATTERN = Pattern.compile("^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$");

    private final KnowledgeChunkMapper knowledgeChunkMapper;
    private final KnowledgeDocumentMapper knowledgeDocumentMapper;
    private final ObjectMapper objectMapper;

    public KnowledgeChunkService(KnowledgeChunkMapper knowledgeChunkMapper, KnowledgeDocumentMapper knowledgeDocumentMapper, ObjectMapper objectMapper) {
        this.knowledgeChunkMapper = knowledgeChunkMapper;
        this.knowledgeDocumentMapper = knowledgeDocumentMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 按主文档当前内容切分知识片段，保留给旧链路兼容使用。
     *
     * @param document 知识文档
     * @return 新生成的片段数量
     */
    @Transactional(rollbackFor = Exception.class, propagation = Propagation.REQUIRED)
    public int chunk(KnowledgeDocument document) {
        validateDocument(document, document == null ? null : document.getContentText());
        List<ChunkDraft> chunks = splitText(document.getContentText());
        knowledgeChunkMapper.deleteByDocumentId(document.getId());
        insertChunks(document.getId(), null, chunks);
        knowledgeDocumentMapper.updateStatus(document.getId(), "CHUNKED");
        return chunks.size();
    }

    /**
     * 按指定文档版本内容切分知识片段，生成的片段会绑定 document_version_id。
     *
     * @param document 知识文档主记录
     * @param version  知识文档版本记录
     * @return 新生成的片段数量
     */
    @Transactional(rollbackFor = Exception.class, propagation = Propagation.REQUIRED)
    public int chunk(KnowledgeDocument document, KnowledgeDocumentVersion version) {
        if (version == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本不能为空");
        }
        if (version.getId() == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本 ID 不能为空");
        }
        validateDocument(document, version.getContentText());
        if (!document.getId().equals(version.getDocumentId())) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档版本不属于当前文档");
        }

        List<ChunkDraft> chunks = splitParsedBlocks(version.getParsedBlocksJson());
        if (chunks.isEmpty()) {
            chunks = splitText(version.getContentText());
        }
        knowledgeChunkMapper.deleteByDocumentVersionId(version.getId());
        insertChunks(document.getId(), version.getId(), chunks);
        knowledgeDocumentMapper.updateStatus(document.getId(), "CHUNKED");
        return chunks.size();
    }

    /**
     * 校验知识文档和待切分正文是否满足切片条件。
     *
     * @param document    知识文档
     * @param contentText 待切分正文
     */
    private void validateDocument(KnowledgeDocument document, String contentText) {
        if (document == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档不能为空");
        }
        if (document.getId() == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档 ID 不能为空");
        }
        if (contentText == null || contentText.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档内容为空，无法切分");
        }
    }

    /**
     * 批量写入切分后的知识片段。
     *
     * @param documentId        知识文档 ID
     * @param documentVersionId 知识文档版本 ID；旧链路可为空
     * @param chunks            片段草稿列表
     */
    private void insertChunks(Long documentId, Long documentVersionId, List<ChunkDraft> chunks) {
        for (int i = 0; i < chunks.size(); i++) {
            ChunkDraft draft = chunks.get(i);
            knowledgeChunkMapper.insert(KnowledgeChunk.builder()
                    .documentId(documentId)
                    .documentVersionId(documentVersionId)
                    .chunkIndex(i)
                    .chunkType(draft.chunkType())
                    .sectionTitle(draft.sectionTitle())
                    .headingPath(draft.headingPath())
                    .sourceBlockType(draft.sourceBlockType())
                    .sourceMetadataJson(draft.sourceMetadataJson())
                    .content(draft.content())
                    .charCount(draft.content().length())
                    .startOffset(draft.startOffset())
                    .endOffset(draft.endOffset())
                    .prevChunkIndex(i == 0 ? null : i - 1)
                    .nextChunkIndex(i == chunks.size() - 1 ? null : i + 1)
                    .embeddingStatus("PENDING")
                    .build());
        }
    }

    /**
     * 从版本记录中反序列化结构化解析块，并按块语义生成知识片段草稿。
     *
     * @param parsedBlocksJson 版本表中保存的结构化解析块 JSON
     * @return 知识片段草稿列表；没有可用 block 时返回空列表
     */
    private List<ChunkDraft> splitParsedBlocks(String parsedBlocksJson) {
        List<ParsedDocumentBlock> blocks = parseParsedBlocks(parsedBlocksJson);
        if (blocks.isEmpty()) {
            return List.of();
        }

        List<ChunkDraft> chunks = new ArrayList<>();
        ChunkAccumulator accumulator = new ChunkAccumulator();
        SectionContext sectionContext = SectionContext.empty();

        for (ParsedDocumentBlock block : blocks) {
            if (block.type() == ParsedDocumentBlockType.HEADING) {
                flushAccumulator(chunks, accumulator);
                sectionContext = sectionContextFromHeading(block);
                continue;
            }
            if (block.type() == ParsedDocumentBlockType.TABLE_CELL) {
                continue;
            }
            if (block.type() == ParsedDocumentBlockType.TABLE) {
                flushAccumulator(chunks, accumulator);
                chunks.addAll(splitTableBlock(
                        block.text(),
                        sectionContextFromBlock(block, sectionContext),
                        block.type().name(),
                        sourceMetadataJson(block)
                ));
                continue;
            }
            if (block.text() == null || block.text().isBlank()) {
                continue;
            }

            SectionContext effectiveContext = sectionContextFromBlock(block, sectionContext);
            String chunkType = chunkTypeForBlock(block, effectiveContext);
            List<ChunkDraft> blockChunks = splitBlockContent(
                    block.text(),
                    effectiveContext,
                    chunkType,
                    block.type().name(),
                    sourceMetadataJson(block)
            );
            for (ChunkDraft blockChunk : blockChunks) {
                if (accumulator.canAppend(blockChunk)) {
                    accumulator.append(blockChunk);
                } else {
                    flushAccumulator(chunks, accumulator);
                    accumulator.append(blockChunk);
                }
            }
        }

        flushAccumulator(chunks, accumulator);
        return chunks;
    }

    /**
     * 将版本表中的结构化解析块 JSON 转为 Java 对象。
     *
     * @param parsedBlocksJson 结构化解析块 JSON
     * @return 解析块列表
     */
    private List<ParsedDocumentBlock> parseParsedBlocks(String parsedBlocksJson) {
        if (parsedBlocksJson == null || parsedBlocksJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(parsedBlocksJson, new TypeReference<List<ParsedDocumentBlock>>() {
            });
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档结构化解析结果读取失败", e);
        }
    }

    /**
     * 根据 heading block 生成后续正文继承的章节上下文。
     *
     * @param block 标题解析块
     * @return 章节上下文
     */
    private SectionContext sectionContextFromHeading(ParsedDocumentBlock block) {
        String headingPath = block.headingPath() == null || block.headingPath().isBlank() ? block.text() : block.headingPath();
        return new SectionContext(block.text(), headingPath);
    }

    /**
     * 根据解析块自身携带的标题路径或当前标题上下文生成有效章节上下文。
     *
     * @param block 当前解析块
     * @param fallbackContext 当前扫描上下文
     * @return 有效章节上下文
     */
    private SectionContext sectionContextFromBlock(ParsedDocumentBlock block, SectionContext fallbackContext) {
        if (block.headingPath() == null || block.headingPath().isBlank()) {
            return fallbackContext;
        }
        String sectionTitle = lastHeading(block.headingPath());
        return new SectionContext(sectionTitle, block.headingPath());
    }

    /**
     * 从标题路径中提取最后一级标题。
     *
     * @param headingPath 标题路径
     * @return 最后一级标题
     */
    private String lastHeading(String headingPath) {
        String[] parts = headingPath.split("\\s*>\\s*");
        return parts.length == 0 ? headingPath : parts[parts.length - 1];
    }

    /**
     * 根据解析块类型确定 chunk_type。
     *
     * @param block 当前解析块
     * @param sectionContext 当前章节上下文
     * @return chunk 类型
     */
    private String chunkTypeForBlock(ParsedDocumentBlock block, SectionContext sectionContext) {
        return switch (block.type()) {
            case PAGE -> "PAGE";
            case TABLE, TABLE_ROW -> "TABLE";
            case LIST_ITEM -> "LIST";
            default -> sectionContext.sectionTitle() == null ? "TEXT" : "SECTION";
        };
    }

    /**
     * 将一个解析块正文按 chunk 大小切分为一个或多个草稿。
     *
     * @param content 原始块正文
     * @param sectionContext 当前章节上下文
     * @param chunkType chunk 类型
     * @param sourceBlockType 来源解析块类型
     * @param sourceMetadataJson 来源定位元数据 JSON
     * @return chunk 草稿列表
     */
    private List<ChunkDraft> splitBlockContent(
            String content,
            SectionContext sectionContext,
            String chunkType,
            String sourceBlockType,
            String sourceMetadataJson
    ) {
        String normalized = content == null ? "" : content.trim();
        if (normalized.isBlank()) {
            return List.of();
        }
        if (normalized.length() <= CHUNK_SIZE) {
            return List.of(new ChunkDraft(normalized, null, null, chunkType, sectionContext.sectionTitle(), sectionContext.headingPath(), sourceBlockType, sourceMetadataJson));
        }

        List<ChunkDraft> chunks = new ArrayList<>();
        int start = 0;
        while (start < normalized.length()) {
            int end = Math.min(start + CHUNK_SIZE, normalized.length());
            int contentStart = start;
            while (contentStart < end && Character.isWhitespace(normalized.charAt(contentStart))) {
                contentStart++;
            }
            int contentEnd = end;
            while (contentEnd > contentStart && Character.isWhitespace(normalized.charAt(contentEnd - 1))) {
                contentEnd--;
            }
            if (contentStart < contentEnd) {
                chunks.add(new ChunkDraft(
                        normalized.substring(contentStart, contentEnd),
                        null,
                        null,
                        chunkType,
                        sectionContext.sectionTitle(),
                        sectionContext.headingPath(),
                        sourceBlockType,
                        sourceMetadataJson
                ));
            }
            if (end == normalized.length()) {
                break;
            }
            start = Math.max(end - CHUNK_OVERLAP, start + 1);
        }
        return chunks;
    }

    /**
     * 按 Markdown 表格的数据行切分 TABLE block，并在每个片段重复保留表题和表头。
     *
     * <p>普通字符窗口会把一行表格切断并制造 overlap 重复。该方法仅在识别出标准 Markdown
     * 表头和分隔行时启用；无法识别的表格仍回退到通用切分逻辑。</p>
     *
     * @param content            原始表格文本，可包含表题和 Markdown 表格
     * @param sectionContext     当前章节上下文
     * @param sourceBlockType    来源 block 类型
     * @param sourceMetadataJson 来源定位元数据 JSON
     * @return 按完整表格行分组后的 chunk 草稿
     */
    private List<ChunkDraft> splitTableBlock(
            String content,
            SectionContext sectionContext,
            String sourceBlockType,
            String sourceMetadataJson
    ) {
        String normalized = content == null ? "" : content.trim();
        if (normalized.isBlank()) {
            return List.of();
        }

        List<String> lines = normalized.lines()
                .map(String::trim)
                .filter(line -> !line.isBlank())
                .toList();
        int headerIndex = findMarkdownTableHeaderIndex(lines);
        if (headerIndex < 0 || headerIndex + 1 >= lines.size() || !MARKDOWN_TABLE_SEPARATOR_PATTERN.matcher(lines.get(headerIndex + 1)).matches()) {
            return splitBlockContent(normalized, sectionContext, "TABLE", sourceBlockType, sourceMetadataJson);
        }

        String caption = String.join("\n", lines.subList(0, headerIndex));
        String tableHeader = lines.get(headerIndex) + "\n" + lines.get(headerIndex + 1);
        String reusablePrefix = caption.isBlank() ? tableHeader : caption + "\n" + tableHeader;
        List<String> dataRows = lines.subList(headerIndex + 2, lines.size());
        if (dataRows.isEmpty()) {
            return List.of(tableChunkDraft(reusablePrefix, sectionContext, sourceBlockType, sourceMetadataJson));
        }

        List<ChunkDraft> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder(reusablePrefix);
        int currentRowCount = 0;
        for (String row : dataRows) {
            int appendLength = current.isEmpty() ? row.length() : 1 + row.length();
            if (current.length() + appendLength <= CHUNK_SIZE) {
                appendTableLine(current, row);
                currentRowCount++;
                continue;
            }

            if (currentRowCount > 0) {
                chunks.add(tableChunkDraft(current.toString(), sectionContext, sourceBlockType, sourceMetadataJson));
                current = new StringBuilder(reusablePrefix);
                currentRowCount = 0;
            }

            if (current.length() + 1 + row.length() <= CHUNK_SIZE) {
                appendTableLine(current, row);
                currentRowCount = 1;
                continue;
            }

            chunks.addAll(splitOversizedTableRow(reusablePrefix, row, sectionContext, sourceBlockType, sourceMetadataJson));
        }

        if (currentRowCount > 0) {
            chunks.add(tableChunkDraft(current.toString(), sectionContext, sourceBlockType, sourceMetadataJson));
        }
        return chunks;
    }

    /**
     * 查找标准 Markdown 表格的表头行；表头至少需要两个竖线分隔符。
     *
     * @param lines 已去除空行的表格文本行
     * @return 表头行索引；未找到时返回 -1
     */
    private int findMarkdownTableHeaderIndex(List<String> lines) {
        for (int index = 0; index < lines.size(); index++) {
            long separatorCount = lines.get(index).chars().filter(character -> character == '|').count();
            if (separatorCount >= 2) {
                return index;
            }
        }
        return -1;
    }

    /**
     * 将一行表格数据追加到当前片段，保持 Markdown 的逐行结构。
     *
     * @param builder 当前表格片段缓冲区
     * @param line    待追加表格行
     */
    private void appendTableLine(StringBuilder builder, String line) {
        if (!builder.isEmpty()) {
            builder.append('\n');
        }
        builder.append(line);
    }

    /**
     * 处理单行本身超过 chunk 上限的极端表格行，并在每段前保留表题和表头。
     *
     * @param reusablePrefix    每个表格片段需要重复的表题和表头
     * @param row                超长数据行
     * @param sectionContext     当前章节上下文
     * @param sourceBlockType    来源 block 类型
     * @param sourceMetadataJson 来源定位元数据 JSON
     * @return 该超长行对应的多个表格片段
     */
    private List<ChunkDraft> splitOversizedTableRow(
            String reusablePrefix,
            String row,
            SectionContext sectionContext,
            String sourceBlockType,
            String sourceMetadataJson
    ) {
        int maxRowChars = CHUNK_SIZE - reusablePrefix.length() - 1;
        if (maxRowChars <= 0) {
            return splitBlockContent(row, sectionContext, "TABLE", sourceBlockType, sourceMetadataJson);
        }

        List<ChunkDraft> chunks = new ArrayList<>();
        for (int start = 0; start < row.length(); start += maxRowChars) {
            int end = Math.min(start + maxRowChars, row.length());
            chunks.add(tableChunkDraft(
                    reusablePrefix + "\n" + row.substring(start, end),
                    sectionContext,
                    sourceBlockType,
                    sourceMetadataJson
            ));
        }
        return chunks;
    }

    /**
     * 创建带章节和来源信息的表格 chunk 草稿。
     *
     * @param content            表格片段内容
     * @param sectionContext     当前章节上下文
     * @param sourceBlockType    来源 block 类型
     * @param sourceMetadataJson 来源定位元数据 JSON
     * @return 表格 chunk 草稿
     */
    private ChunkDraft tableChunkDraft(
            String content,
            SectionContext sectionContext,
            String sourceBlockType,
            String sourceMetadataJson
    ) {
        return new ChunkDraft(
                content,
                null,
                null,
                "TABLE",
                sectionContext.sectionTitle(),
                sectionContext.headingPath(),
                sourceBlockType,
                sourceMetadataJson
        );
    }

    /**
     * 将解析块上的定位信息压缩为 JSON，避免为每种文件格式不断新增数据库列。
     *
     * @param block 解析块
     * @return source_metadata_json；没有定位信息时返回 null
     */
    private String sourceMetadataJson(ParsedDocumentBlock block) {
        Map<String, String> metadata = new LinkedHashMap<>(block.metadata());
        putMetadata(metadata, "pageNumber", block.pageNumber());
        putMetadata(metadata, "sheetName", block.sheetName());
        putMetadata(metadata, "rowIndex", block.rowIndex());
        putMetadata(metadata, "columnIndex", block.columnIndex());
        putMetadata(metadata, "headingLevel", block.headingLevel());
        putMetadata(metadata, "headingPath", block.headingPath());
        putMetadata(metadata, "objectKey", block.objectKey());
        putMetadata(metadata, "mimeType", block.mimeType());
        if (metadata.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(BAD_REQUEST, "知识片段来源元数据序列化失败", e);
        }
    }

    /**
     * 将非空元数据写入 Map。
     *
     * @param metadata 元数据 Map
     * @param key 元数据键
     * @param value 元数据值
     */
    private void putMetadata(Map<String, String> metadata, String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            metadata.put(key, value.toString());
        }
    }
    /**
     * 按标题和段落结构切分文本，并保留每个片段在归一化文本中的起止位置。
     *
     * @param text 待切分的知识文档正文
     * @return 带内容、标题路径和字符偏移量的片段草稿列表
     */
    private List<ChunkDraft> splitText(String text) {
        String normalized = text == null ? "" : text.trim();
        if (normalized.isBlank()) {
            return List.of();
        }

        List<TextBlock> blocks = parseTextBlocks(normalized);
        List<ChunkDraft> chunks = new ArrayList<>();
        ChunkAccumulator accumulator = new ChunkAccumulator();
        String[] headingStack = new String[6];
        SectionContext sectionContext = SectionContext.empty();

        for (TextBlock block : blocks) {
            if (block.heading()) {
                flushAccumulator(chunks, accumulator);
                sectionContext = updateSectionContext(headingStack, block.headingLevel(), block.content());
                continue;
            }

            List<ChunkDraft> paragraphChunks = splitOversizedBlock(block, sectionContext);
            for (ChunkDraft paragraphChunk : paragraphChunks) {
                if (accumulator.canAppend(paragraphChunk)) {
                    accumulator.append(paragraphChunk);
                } else {
                    flushAccumulator(chunks, accumulator);
                    accumulator.append(paragraphChunk);
                }
            }
        }

        flushAccumulator(chunks, accumulator);
        return chunks;
    }

    /**
     * 解析文本中的标题行和正文段落，正文段落以空行为边界。
     *
     * @param text 已完成首尾空白清理的文档正文
     * @return 标题块和段落块的有序列表
     */
    private List<TextBlock> parseTextBlocks(String text) {
        List<TextBlock> blocks = new ArrayList<>();
        int paragraphStart = -1;
        int paragraphEnd = -1;

        for (Line line : scanLines(text)) {
            String trimmed = line.content().trim();
            if (trimmed.isBlank()) {
                addParagraphBlock(blocks, text, paragraphStart, paragraphEnd);
                paragraphStart = -1;
                paragraphEnd = -1;
                continue;
            }

            Heading heading = parseHeading(trimmed);
            if (heading != null) {
                addParagraphBlock(blocks, text, paragraphStart, paragraphEnd);
                paragraphStart = -1;
                paragraphEnd = -1;
                blocks.add(TextBlock.heading(heading.title(), line.startOffset(), line.endOffset(), heading.level()));
                continue;
            }

            int contentStart = trimLineStart(line);
            int contentEnd = trimLineEnd(line);
            if (paragraphStart < 0) {
                paragraphStart = contentStart;
            }
            paragraphEnd = contentEnd;
        }

        addParagraphBlock(blocks, text, paragraphStart, paragraphEnd);
        return blocks;
    }

    /**
     * 将当前已扫描到的段落加入文本块列表。
     *
     * @param blocks 段落要写入的目标列表
     * @param text 原始归一化文本
     * @param paragraphStart 段落起始字符偏移量
     * @param paragraphEnd 段落结束字符偏移量
     */
    private void addParagraphBlock(List<TextBlock> blocks, String text, int paragraphStart, int paragraphEnd) {
        if (paragraphStart >= 0 && paragraphEnd > paragraphStart) {
            blocks.add(TextBlock.paragraph(text.substring(paragraphStart, paragraphEnd), paragraphStart, paragraphEnd));
        }
    }

    /**
     * 扫描文本行，同时记录每一行在原文中的起止位置。
     *
     * @param text 已完成首尾空白清理的文档正文
     * @return 包含行内容和字符偏移量的行列表
     */
    private List<Line> scanLines(String text) {
        List<Line> lines = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            int lineStart = index;
            int lineEnd = index;
            while (lineEnd < text.length() && text.charAt(lineEnd) != '\n' && text.charAt(lineEnd) != '\r') {
                lineEnd++;
            }

            lines.add(new Line(text.substring(lineStart, lineEnd), lineStart, lineEnd));

            if (lineEnd >= text.length()) {
                break;
            }

            index = lineEnd + 1;
            if (text.charAt(lineEnd) == '\r' && index < text.length() && text.charAt(index) == '\n') {
                index++;
            }
        }
        return lines;
    }

    /**
     * 从一行文本中识别标题，支持 Markdown 标题、中文编号标题、数字编号标题和章节标题。
     *
     * @param trimmedLine 已去除首尾空白的单行文本
     * @return 标题信息；非标题行返回 null
     */
    private Heading parseHeading(String trimmedLine) {
        Matcher markdownMatcher = MARKDOWN_HEADING_PATTERN.matcher(trimmedLine);
        if (markdownMatcher.matches()) {
            return new Heading(markdownMatcher.group(1).length(), markdownMatcher.group(2).trim());
        }

        Matcher chapterMatcher = CHAPTER_HEADING_PATTERN.matcher(trimmedLine);
        if (chapterMatcher.matches()) {
            return new Heading(1, trimmedLine);
        }

        Matcher chineseNumberMatcher = CHINESE_NUMBER_HEADING_PATTERN.matcher(trimmedLine);
        if (chineseNumberMatcher.matches()) {
            return new Heading(1, trimmedLine);
        }

        Matcher arabicNumberMatcher = ARABIC_NUMBER_HEADING_PATTERN.matcher(trimmedLine);
        if (arabicNumberMatcher.matches()) {
            return new Heading(2, trimmedLine);
        }

        return null;
    }

    /**
     * 更新标题栈，并生成当前段落应继承的标题上下文。
     *
     * @param headingStack 当前标题栈
     * @param level 新标题层级
     * @param title 新标题文本
     * @return 当前 section 的标题和完整标题路径
     */
    private SectionContext updateSectionContext(String[] headingStack, int level, String title) {
        int normalizedLevel = Math.max(1, Math.min(level, headingStack.length));
        headingStack[normalizedLevel - 1] = title;
        Arrays.fill(headingStack, normalizedLevel, headingStack.length, null);

        List<String> path = new ArrayList<>();
        for (String heading : headingStack) {
            if (heading != null && !heading.isBlank()) {
                path.add(heading);
            }
        }
        String headingPath = path.isEmpty() ? null : String.join(" > ", path);
        return new SectionContext(title, headingPath);
    }

    /**
     * 将超出最大长度的段落回退为固定窗口切分，较短段落原样返回。
     *
     * @param block 段落文本块
     * @param sectionContext 当前标题上下文
     * @return 一个或多个可入库的 chunk 草稿
     */
    private List<ChunkDraft> splitOversizedBlock(TextBlock block, SectionContext sectionContext) {
        if (block.content().length() <= CHUNK_SIZE) {
            return List.of(toChunkDraft(block.content(), block.startOffset(), block.endOffset(), sectionContext));
        }

        List<ChunkDraft> chunks = new ArrayList<>();
        int start = 0;
        while (start < block.content().length()) {
            int end = Math.min(start + CHUNK_SIZE, block.content().length());
            int contentStart = start;
            while (contentStart < end && Character.isWhitespace(block.content().charAt(contentStart))) {
                contentStart++;
            }
            int contentEnd = end;
            while (contentEnd > contentStart && Character.isWhitespace(block.content().charAt(contentEnd - 1))) {
                contentEnd--;
            }

            if (contentStart < contentEnd) {
                chunks.add(toChunkDraft(
                        block.content().substring(contentStart, contentEnd),
                        block.startOffset() + contentStart,
                        block.startOffset() + contentEnd,
                        sectionContext
                ));
            }
            if (end == block.content().length()) {
                break;
            }
            start = Math.max(end - CHUNK_OVERLAP, start + 1);
        }
        return chunks;
    }

    /**
     * 根据正文内容和标题上下文创建 chunk 草稿。
     *
     * @param content chunk 正文
     * @param startOffset chunk 起始字符偏移量
     * @param endOffset chunk 结束字符偏移量
     * @param sectionContext 当前标题上下文
     * @return 可入库的 chunk 草稿
     */
    private ChunkDraft toChunkDraft(String content, int startOffset, int endOffset, SectionContext sectionContext) {
        return new ChunkDraft(
                content,
                startOffset,
                endOffset,
                sectionContext.sectionTitle() == null ? "TEXT" : "SECTION",
                sectionContext.sectionTitle(),
                sectionContext.headingPath(),
                null,
                null
        );
    }

    /**
     * 将累积器中的 chunk 写入结果列表，并清空累积器。
     *
     * @param chunks chunk 草稿结果列表
     * @param accumulator 当前正在聚合的 chunk 累积器
     */
    private void flushAccumulator(List<ChunkDraft> chunks, ChunkAccumulator accumulator) {
        ChunkDraft chunk = accumulator.toChunkDraft();
        if (chunk != null) {
            chunks.add(chunk);
            accumulator.clear();
        }
    }

    /**
     * 计算行内容去除左侧空白后的起始偏移量。
     *
     * @param line 待处理的行
     * @return 行正文起始偏移量
     */
    private int trimLineStart(Line line) {
        int offset = 0;
        while (offset < line.content().length() && Character.isWhitespace(line.content().charAt(offset))) {
            offset++;
        }
        return line.startOffset() + offset;
    }

    /**
     * 计算行内容去除右侧空白后的结束偏移量。
     *
     * @param line 待处理的行
     * @return 行正文结束偏移量
     */
    private int trimLineEnd(Line line) {
        int offset = line.content().length();
        while (offset > 0 && Character.isWhitespace(line.content().charAt(offset - 1))) {
            offset--;
        }
        return line.startOffset() + offset;
    }

    /**
     * 表示尚未入库的知识片段草稿，用于在切分阶段携带内容和字符偏移量。
     */
    private record ChunkDraft(
            String content,
            Integer startOffset,
            Integer endOffset,
            String chunkType,
            String sectionTitle,
            String headingPath,
            String sourceBlockType,
            String sourceMetadataJson
    ) {
    }

    /**
     * 表示文本扫描得到的基础块，可能是标题块或正文段落块。
     */
    private record TextBlock(
            String content,
            Integer startOffset,
            Integer endOffset,
            boolean heading,
            int headingLevel
    ) {
        static TextBlock heading(String content, int startOffset, int endOffset, int headingLevel) {
            return new TextBlock(content, startOffset, endOffset, true, headingLevel);
        }

        static TextBlock paragraph(String content, int startOffset, int endOffset) {
            return new TextBlock(content, startOffset, endOffset, false, 0);
        }
    }

    /**
     * 表示文本中的单行内容和该行在原文中的起止位置。
     */
    private record Line(String content, int startOffset, int endOffset) {
    }

    /**
     * 表示已识别出的标题层级和标题文本。
     */
    private record Heading(int level, String title) {
    }

    /**
     * 表示当前正文段落继承的标题信息。
     */
    private record SectionContext(String sectionTitle, String headingPath) {
        static SectionContext empty() {
            return new SectionContext(null, null);
        }
    }

    /**
     * 聚合同一标题上下文下的相邻短段落，避免产生过碎 chunk。
     */
    private static class ChunkAccumulator {
        private final StringBuilder content = new StringBuilder();
        private Integer startOffset;
        private Integer endOffset;
        private String chunkType;
        private String sectionTitle;
        private String headingPath;
        private String sourceBlockType;
        private String sourceMetadataJson;

        /**
         * 判断一个 chunk 草稿是否可以继续并入当前累积器。
         *
         * @param chunk 待追加的 chunk 草稿
         * @return 可以追加返回 true，否则返回 false
         */
        boolean canAppend(ChunkDraft chunk) {
            if (content.isEmpty()) {
                return true;
            }
            return sameText(chunkType, chunk.chunkType())
                    && sameText(sectionTitle, chunk.sectionTitle())
                    && sameText(headingPath, chunk.headingPath())
                    && sameText(sourceBlockType, chunk.sourceBlockType())
                    && sameText(sourceMetadataJson, chunk.sourceMetadataJson())
                    && content.length() + 2 + chunk.content().length() <= CHUNK_SIZE;
        }

        /**
         * 将一个 chunk 草稿追加到当前累积器。
         *
         * @param chunk 待追加的 chunk 草稿
         */
        void append(ChunkDraft chunk) {
            if (content.isEmpty()) {
                startOffset = chunk.startOffset();
                chunkType = chunk.chunkType();
                sectionTitle = chunk.sectionTitle();
                headingPath = chunk.headingPath();
                sourceBlockType = chunk.sourceBlockType();
                sourceMetadataJson = chunk.sourceMetadataJson();
            } else {
                content.append("\n\n");
            }
            content.append(chunk.content());
            endOffset = chunk.endOffset();
        }

        /**
         * 将当前累积内容转换为 chunk 草稿。
         *
         * @return 当前累积 chunk；累积器为空时返回 null
         */
        ChunkDraft toChunkDraft() {
            if (content.isEmpty()) {
                return null;
            }
            return new ChunkDraft(content.toString(), startOffset, endOffset, chunkType, sectionTitle, headingPath, sourceBlockType, sourceMetadataJson);
        }

        /**
         * 清空当前累积器，准备聚合下一个 chunk。
         */
        void clear() {
            content.setLength(0);
            startOffset = null;
            endOffset = null;
            chunkType = null;
            sectionTitle = null;
            headingPath = null;
            sourceBlockType = null;
            sourceMetadataJson = null;
        }

        /**
         * 判断两个可空字符串是否一致。
         *
         * @param first 第一个字符串
         * @param second 第二个字符串
         * @return 两者均为空或内容相同返回 true
         */
        private boolean sameText(String first, String second) {
            return first == null ? second == null : first.equals(second);
        }
    }
}
