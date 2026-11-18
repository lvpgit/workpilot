package com.workpilot.module.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.entity.KnowledgeChunk;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.service.impl.KnowledgeChunkService;
import com.workpilot.service.parser.ParsedDocumentBlock;
import com.workpilot.service.parser.ParsedDocumentBlockType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class KnowledgeChunkServiceTest {
    @Mock
    private KnowledgeChunkMapper knowledgeChunkMapper;

    @Mock
    private KnowledgeDocumentMapper knowledgeDocumentMapper;

    private KnowledgeChunkService service;

    @BeforeEach
    void setUp() {
        service = new KnowledgeChunkService(knowledgeChunkMapper, knowledgeDocumentMapper, new ObjectMapper());
    }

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
    void chunkVersionUsesParsedBlocksAsSourceMetadata() {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(15L)
                .contentText("fallback")
                .build();
        KnowledgeDocumentVersion version = KnowledgeDocumentVersion.builder()
                .id(99L)
                .documentId(15L)
                .contentText("fallback")
                .parsedBlocksJson("""
                        [
                          {"type":"HEADING","text":"权限申请","headingLevel":1,"headingPath":"权限申请","metadata":{}},
                          {"type":"PAGE","text":"员工需要提交权限申请。","pageNumber":3,"metadata":{}}
                        ]
                        """)
                .build();

        int count = service.chunk(document, version);

        assertThat(count).isEqualTo(1);
        ArgumentCaptor<KnowledgeChunk> captor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(knowledgeChunkMapper).insert(captor.capture());
        KnowledgeChunk chunk = captor.getValue();
        assertThat(chunk.getDocumentVersionId()).isEqualTo(99L);
        assertThat(chunk.getChunkType()).isEqualTo("PAGE");
        assertThat(chunk.getSectionTitle()).isEqualTo("权限申请");
        assertThat(chunk.getHeadingPath()).isEqualTo("权限申请");
        assertThat(chunk.getSourceBlockType()).isEqualTo("PAGE");
        assertThat(chunk.getSourceMetadataJson()).contains("\"pageNumber\":\"3\"");
        assertThat(chunk.getContent()).isEqualTo("员工需要提交权限申请。");
        verify(knowledgeChunkMapper).deleteByDocumentVersionId(99L);
        verify(knowledgeDocumentMapper).updateStatus(15L, "CHUNKED");
    }

    @Test
    void chunkVersionSplitsMarkdownTableByCompleteRowsAndRepeatsHeader() throws Exception {
        KnowledgeDocument document = KnowledgeDocument.builder()
                .id(16L)
                .contentText("fallback")
                .build();
        List<String> rows = java.util.stream.IntStream.rangeClosed(1, 8)
                .mapToObj(index -> "| %d | %s |".formatted(index, "规则说明".repeat(45)))
                .toList();
        String table = "表 1 响应规则\n| 序号 | 说明 |\n| --- | --- |\n" + String.join("\n", rows);
        String parsedBlocksJson = new ObjectMapper().writeValueAsString(List.of(
                ParsedDocumentBlock.headingAwareBlock(ParsedDocumentBlockType.HEADING, "响应规则", 1, "响应规则"),
                new ParsedDocumentBlock(
                        ParsedDocumentBlockType.TABLE,
                        table,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "响应规则",
                        null,
                        "application/pdf",
                        Map.of("parser", "docling")
                )
        ));
        KnowledgeDocumentVersion version = KnowledgeDocumentVersion.builder()
                .id(100L)
                .documentId(16L)
                .contentText("fallback")
                .parsedBlocksJson(parsedBlocksJson)
                .build();

        int count = service.chunk(document, version);

        assertThat(count).isGreaterThan(1);
        ArgumentCaptor<KnowledgeChunk> captor = ArgumentCaptor.forClass(KnowledgeChunk.class);
        verify(knowledgeChunkMapper, org.mockito.Mockito.times(count)).insert(captor.capture());
        List<KnowledgeChunk> chunks = captor.getAllValues();
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.getChunkType()).isEqualTo("TABLE");
            assertThat(chunk.getContent()).contains("表 1 响应规则", "| 序号 | 说明 |", "| --- | --- |");
            assertThat(chunk.getContent().length()).isLessThanOrEqualTo(800);
        });
        for (String row : rows) {
            assertThat(chunks.stream().filter(chunk -> chunk.getContent().contains(row)).toList()).hasSize(1);
        }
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
