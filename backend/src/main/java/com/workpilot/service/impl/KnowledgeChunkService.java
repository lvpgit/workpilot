package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

    private final KnowledgeChunkMapper knowledgeChunkMapper;
    private final KnowledgeDocumentMapper knowledgeDocumentMapper;

    public KnowledgeChunkService(KnowledgeChunkMapper knowledgeChunkMapper, KnowledgeDocumentMapper knowledgeDocumentMapper) {
        this.knowledgeChunkMapper = knowledgeChunkMapper;
        this.knowledgeDocumentMapper = knowledgeDocumentMapper;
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

        List<ChunkDraft> chunks = splitText(version.getContentText());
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
                sectionContext.headingPath()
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
            String headingPath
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
            return new ChunkDraft(content.toString(), startOffset, endOffset, chunkType, sectionTitle, headingPath);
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
