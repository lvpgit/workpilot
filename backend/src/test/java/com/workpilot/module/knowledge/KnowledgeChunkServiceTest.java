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
        assertThat(chunks.get(0).getChunkType()).isEqualTo("TEXT");
        assertThat(chunks.get(0).getCharCount()).isEqualTo(800);
        assertThat(chunks.get(0).getStartOffset()).isEqualTo(0);
        assertThat(chunks.get(0).getEndOffset()).isEqualTo(800);
        assertThat(chunks.get(0).getPrevChunkIndex()).isNull();
        assertThat(chunks.get(0).getNextChunkIndex()).isEqualTo(1);
        assertThat(chunks.get(0).getEmbeddingStatus()).isEqualTo("PENDING");
        assertThat(chunks.get(1).getChunkIndex()).isEqualTo(1);
        assertThat(chunks.get(1).getChunkType()).isEqualTo("TEXT");
        assertThat(chunks.get(1).getCharCount()).isEqualTo(220);
        assertThat(chunks.get(1).getStartOffset()).isEqualTo(680);
        assertThat(chunks.get(1).getEndOffset()).isEqualTo(900);
        assertThat(chunks.get(1).getPrevChunkIndex()).isEqualTo(0);
        assertThat(chunks.get(1).getNextChunkIndex()).isNull();
        assertThat(chunks.get(1).getEmbeddingStatus()).isEqualTo("PENDING");
        verify(knowledgeDocumentMapper).updateStatus(12L, "CHUNKED");
    }

    @Test
    void chunkUsesMarkdownHeadingsAsSectionMetadata() {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(13L)
                .contentText("""
                        # 支付处理
                        支付失败需要先查看订单状态。

                        确认支付渠道回调是否成功。

                        ## 超时处理
                        如果支付网关超时，先查询网关状态。
                        """)
                .build();

        int count = service.chunk(document);

        assertThat(count).isEqualTo(2);
        ArgumentCaptor<KnowledgeChunk> captor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(knowledgeChunkMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        List<KnowledgeChunk> chunks = captor.getAllValues();
        assertThat(chunks.get(0).getChunkType()).isEqualTo("SECTION");
        assertThat(chunks.get(0).getSectionTitle()).isEqualTo("支付处理");
        assertThat(chunks.get(0).getHeadingPath()).isEqualTo("支付处理");
        assertThat(chunks.get(0).getContent()).isEqualTo("支付失败需要先查看订单状态。\n\n确认支付渠道回调是否成功。");
        assertThat(chunks.get(0).getStartOffset()).isGreaterThan(0);
        assertThat(chunks.get(0).getEndOffset()).isLessThan(chunks.get(1).getStartOffset());

        assertThat(chunks.get(1).getChunkType()).isEqualTo("SECTION");
        assertThat(chunks.get(1).getSectionTitle()).isEqualTo("超时处理");
        assertThat(chunks.get(1).getHeadingPath()).isEqualTo("支付处理 > 超时处理");
        assertThat(chunks.get(1).getContent()).isEqualTo("如果支付网关超时，先查询网关状态。");
        assertThat(chunks.get(1).getPrevChunkIndex()).isEqualTo(0);
        assertThat(chunks.get(1).getNextChunkIndex()).isNull();
        verify(knowledgeDocumentMapper).updateStatus(13L, "CHUNKED");
    }

    @Test
    void chunkRecognizesChineseNumberedHeadings() {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(14L)
                .contentText("""
                        一、登录问题
                        用户无法登录时，先检查账号状态。

                        1. 密码错误处理
                        引导用户重置密码。
                        """)
                .build();

        int count = service.chunk(document);

        assertThat(count).isEqualTo(2);
        ArgumentCaptor<KnowledgeChunk> captor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(knowledgeChunkMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        List<KnowledgeChunk> chunks = captor.getAllValues();
        assertThat(chunks.get(0).getSectionTitle()).isEqualTo("一、登录问题");
        assertThat(chunks.get(0).getHeadingPath()).isEqualTo("一、登录问题");
        assertThat(chunks.get(0).getContent()).isEqualTo("用户无法登录时，先检查账号状态。");
        assertThat(chunks.get(1).getSectionTitle()).isEqualTo("1. 密码错误处理");
        assertThat(chunks.get(1).getHeadingPath()).isEqualTo("一、登录问题 > 1. 密码错误处理");
        assertThat(chunks.get(1).getContent()).isEqualTo("引导用户重置密码。");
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
