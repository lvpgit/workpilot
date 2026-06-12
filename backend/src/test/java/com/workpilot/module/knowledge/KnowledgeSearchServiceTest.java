package com.workpilot.module.knowledge;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import com.workpilot.service.impl.KnowledgeSearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeSearchServiceTest {
    @Mock
    private EmbeddingService embeddingService;

    @Mock
    private VectorStoreService vectorStoreService;

    @Mock
    private KnowledgeDocumentMapper documentMapper;

    @Test
    void searchEmbedsQueryAndSearchesVectorStore() {
        KnowledgeSearchService service = new KnowledgeSearchService(embeddingService, vectorStoreService, documentMapper);
        String query = "知识库上传与解析说明？";
        List<Float> embedding = List.of(0.1f, 0.2f);
        KnowledgeSearchResult result = new KnowledgeSearchResult(
                1L,
                null,
                null,
                2L,
                0,
                "SECTION",
                "上传说明",
                "知识库 > 上传说明",
                "知识片段",
                4,
                10,
                14,
                null,
                1,
                0.95
        );
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(1L)
                .title("知识库上传说明")
                .fileName("knowledge.md")
                .build();

        when(embeddingService.embed(query)).thenReturn(embedding);
        when(vectorStoreService.searchKnowledgeChunks(embedding, 5)).thenReturn(List.of(result));
        when(documentMapper.findByIds(List.of(1L))).thenReturn(List.of(document));

        List<KnowledgeSearchResult> results = service.search(query);

        assertThat(results).containsExactly(new KnowledgeSearchResult(
                1L,
                "知识库上传说明",
                "knowledge.md",
                2L,
                0,
                "SECTION",
                "上传说明",
                "知识库 > 上传说明",
                "知识片段",
                4,
                10,
                14,
                null,
                1,
                0.95
        ));
        verify(embeddingService).embed(query);
        verify(vectorStoreService).searchKnowledgeChunks(embedding, 5);
        verify(documentMapper).findByIds(List.of(1L));
    }

    @Test
    void searchRejectsBlankQuery() {
        KnowledgeSearchService service = new KnowledgeSearchService(embeddingService, vectorStoreService, documentMapper);

        assertThatThrownBy(() -> service.search(" "))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("检索问题不能为空");
    }
}
