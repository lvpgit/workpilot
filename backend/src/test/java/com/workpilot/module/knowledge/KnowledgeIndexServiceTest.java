package com.workpilot.module.knowledge;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeEmbedding;
import com.workpilot.pojo.vo.SparseEmbeddingVector;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import com.workpilot.service.impl.KnowledgeIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeIndexServiceTest {
    @Mock
    private KnowledgeChunkMapper chunkMapper;

    @Mock
    private EmbeddingService embeddingService;

    @Mock
    private VectorStoreService vectorStoreService;

    @Mock
    private KnowledgeDocumentMapper documentMapper;

    @InjectMocks
    private KnowledgeIndexService service;

    @Test
    void indexEmbedsPendingChunksAndUpdatesDocumentStatus() {
        KnowledgeChunk first = KnowledgeChunk.builder()
                .id(1L)
                .headingPath("支付处理 > 失败排查")
                .content("支付失败排查")
                .build();
        KnowledgeChunk second = KnowledgeChunk.builder()
                .id(2L)
                .content("登录会话排查")
                .build();
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(9L)
                .title("运维排障手册")
                .fileName("runbook.md")
                .build();
        when(chunkMapper.findPendingByDocumentId(9L)).thenReturn(List.of(first, second));
        when(documentMapper.findById(9L)).thenReturn(document);
        KnowledgeEmbedding firstEmbedding = new KnowledgeEmbedding(
                List.of(0.1f, 0.2f),
                new SparseEmbeddingVector(List.of(1), List.of(1.0f))
        );
        KnowledgeEmbedding secondEmbedding = new KnowledgeEmbedding(
                List.of(0.3f, 0.4f),
                new SparseEmbeddingVector(List.of(2), List.of(1.0f))
        );
        when(embeddingService.embedKnowledge("标题路径：支付处理 > 失败排查\n正文：支付失败排查")).thenReturn(firstEmbedding);
        when(embeddingService.embedKnowledge("登录会话排查")).thenReturn(secondEmbedding);
        when(vectorStoreService.upsertKnowledgeChunk(document, first, firstEmbedding)).thenReturn("vector-1");
        when(vectorStoreService.upsertKnowledgeChunk(document, second, secondEmbedding)).thenReturn("vector-2");

        service.index(9L);

        verify(embeddingService).embedKnowledge("标题路径：支付处理 > 失败排查\n正文：支付失败排查");
        verify(embeddingService).embedKnowledge("登录会话排查");
        verify(chunkMapper).markIndexed(1L, "vector-1");
        verify(chunkMapper).markIndexed(2L, "vector-2");
        verify(documentMapper).updateStatus(9L, "INDEXED");
    }

    @Test
    void indexRejectsNullDocumentId() {
        assertThatThrownBy(() -> service.index(null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("文档 ID 不能为空");
    }
}
