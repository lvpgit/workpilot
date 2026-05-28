package com.workpilot.service.impl;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
public class KnowledgeChunkService {
    private final KnowledgeChunkMapper knowledgeChunkMapper;
    private final KnowledgeDocumentMapper knowledgeDocumentMapper;

    public KnowledgeChunkService(KnowledgeChunkMapper knowledgeChunkMapper, KnowledgeDocumentMapper knowledgeDocumentMapper) {
        this.knowledgeChunkMapper = knowledgeChunkMapper;
        this.knowledgeDocumentMapper = knowledgeDocumentMapper;
    }

    /**
     * 切分知识文档
     *
     * @param document
     */
    //和调用者在同一个事务中，调用者如果没有事务，则新建一个事务
    @Transactional(rollbackFor = Exception.class, propagation = Propagation.REQUIRED)
    public int chunk(KnowledgeDocument document) {
        if (document.getId() == null) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档 ID 不能为空");
        }
        if (document.getContentText() == null || document.getContentText().isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "知识文档内容为空，无法切分");
        }

        List<String> chunks = splitText(document.getContentText());

        // 删除旧数据
        knowledgeChunkMapper.deleteByDocumentId(document.getId());

        for (int i = 0; i < chunks.size(); i++) {
            String content = chunks.get(i);
            knowledgeChunkMapper.insert(KnowledgeChunk.builder()
                    .documentId(document.getId())
                    .chunkIndex(i)
                    .content(content)
                    .charCount(content.length())
                    .embeddingStatus("PENDING")
                    .build());
        }

        knowledgeDocumentMapper.updateStatus(document.getId(), "CHUNKED");
        return chunks.size();
    }

    /**
     * 切分文本
     *
     * @param text
     * @return
     */
    private List<String> splitText(String text) {
        int chunkSize = 800;
        int overlap = 120;

        List<String> chunks = new ArrayList<>();
        String normalized = text == null ? "" : text.trim();

        if (normalized.isBlank()) {
            return chunks;
        }

        // 循环切分, 每个 chunk 大小为 chunkSize，且相邻 chunk 之间有 overlap 字符的重叠，以保持上下文连续性。
        int start = 0;
        while (start < normalized.length()) {
            // 计算当前 chunk 的结束位置，确保不超过文本长度
            int end = Math.min(start + chunkSize, normalized.length());
            String chunk = normalized.substring(start, end).trim();

            if (!chunk.isBlank()) {
                chunks.add(chunk);
            }
            if (end == normalized.length()) {
                break;
            }

            // 移动到下一个 chunk 的起始位置
            start = Math.max(end - overlap, start + 1);
        }

        return chunks;
    }
}
