package com.workpilot.module.knowledge;

import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.impl.KnowledgeChunkService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class KnowledgeChunkServiceTest {
    @Mock
    private KnowledgeChunkMapper knowledgeChunkMapper;

    @Mock
    private KnowledgeDocumentMapper knowledgeDocumentMapper;

    @InjectMocks
    private KnowledgeChunkService service;

    @Test
    void chunkSplitsDocumentAndUpdatesStatus() {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(12L)
                .contentText("a".repeat(900))
                .build();

        int count = service.chunk(document);

        assertThat(count).isEqualTo(2);
        verify(knowledgeChunkMapper).deleteByDocumentId(12L);
        ArgumentCaptor<KnowledgeChunk> captor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(knowledgeChunkMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        List<KnowledgeChunk> chunks = captor.getAllValues();
        assertThat(chunks.get(0).getDocumentId()).isEqualTo(12L);
        assertThat(chunks.get(0).getChunkIndex()).isEqualTo(0);
        assertThat(chunks.get(0).getCharCount()).isEqualTo(800);
        assertThat(chunks.get(0).getEmbeddingStatus()).isEqualTo("PENDING");
        assertThat(chunks.get(1).getChunkIndex()).isEqualTo(1);
        assertThat(chunks.get(1).getCharCount()).isEqualTo(220);
        assertThat(chunks.get(1).getEmbeddingStatus()).isEqualTo("PENDING");
        verify(knowledgeDocumentMapper).updateStatus(12L, "CHUNKED");
    }

    @Test
    void chunkRejectsEmptyContent() {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(12L)
                .contentText(" ")
                .build();

        assertThatThrownBy(() -> service.chunk(document))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("知识文档内容为空，无法切分");
    }
}
