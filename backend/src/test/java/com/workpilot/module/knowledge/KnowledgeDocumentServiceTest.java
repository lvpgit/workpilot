package com.workpilot.module.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workpilot.mapper.KnowledgeChunkMapper;
import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.mapper.KnowledgeDocumentVersionMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.service.VectorStoreService;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.KnowledgeChunkService;
import com.workpilot.service.impl.KnowledgeDocumentService;
import com.workpilot.service.impl.KnowledgeIndexService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeDocumentServiceTest {
    @Mock
    private KnowledgeDocumentMapper mapper;

    @Mock
    private KnowledgeDocumentVersionMapper versionMapper;

    @Mock
    private KnowledgeChunkMapper chunkMapper;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private ObjectStorageService objectStorageService;

    @Mock
    private KnowledgeChunkService knowledgeChunkService;

    @Mock
    private KnowledgeIndexService knowledgeIndexService;

    @Mock
    private VectorStoreService vectorStoreService;

    @Mock
    private DocumentParserService documentParserService;

    private KnowledgeDocumentService service;

    @BeforeEach
    void setUp() {
        service = new KnowledgeDocumentService(
                mapper,
                versionMapper,
                chunkMapper,
                auditLogService,
                objectStorageService,
                knowledgeChunkService,
                knowledgeIndexService,
                vectorStoreService,
                documentParserService,
                new ObjectMapper()
        );
    }

    @Test
    void createPersistsDocumentAndAuditLog() {
        doAnswer(invocation -> {
            KnowledgeDocument param = invocation.getArgument(0);
            param.setId(9L);
            return null;
        }).when(mapper).insert(any(KnowledgeDocument.class));

        Long id = service.create(new CreateKnowledgeDocumentRequest("Payment Runbook", "SRE", "MARKDOWN"));

        assertThat(id).isEqualTo(9L);
        verify(auditLogService).record(
                eq("知识文档创建"),
                eq("知识文档"),
                eq("9"),
                eq("创建知识文档：Payment Runbook")
        );
    }

    @Test
    void uploadStoresParsedDocumentAndIndexesFirstVersion() {
        byte[] content = "# Payment Runbook".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "runbook.md", "text/markdown", content);
        when(documentParserService.parse(eq("runbook.md"), eq("text/markdown"), any(byte[].class)))
                .thenReturn(new ParsedDocument("MARKDOWN", "# Payment Runbook"));
        doAnswer(invocation -> {
            KnowledgeDocument param = invocation.getArgument(0);
            param.setId(10L);
            return null;
        }).when(mapper).insert(any(KnowledgeDocument.class));
        doAnswer(invocation -> {
            KnowledgeDocumentVersion version = invocation.getArgument(0);
            version.setId(77L);
            return null;
        }).when(versionMapper).insert(any(KnowledgeDocumentVersion.class));

        Long id = service.upload("Payment Runbook", "SRE", file);

        assertThat(id).isEqualTo(10L);
        verify(objectStorageService).upload(any(String.class), any(byte[].class), eq("text/markdown"));
        verify(versionMapper).insert(any(KnowledgeDocumentVersion.class));
        verify(knowledgeChunkService).chunk(any(KnowledgeDocument.class), any(KnowledgeDocumentVersion.class));
        verify(knowledgeIndexService).indexVersion(77L);
        verify(mapper).updateActiveFileSnapshot(
                eq(10L),
                eq("MARKDOWN"),
                any(String.class),
                eq("runbook.md"),
                eq((long) content.length),
                eq("# Payment Runbook")
        );
        verify(auditLogService).record(
                eq("知识文档上传"),
                eq("知识文档"),
                eq("10"),
                eq("上传知识文档：Payment Runbook，版本：v1")
        );
    }

    @Test
    void uploadPropagatesUnsupportedFileTypeFromParserService() {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "runbook.exe",
                "application/octet-stream",
                "content".getBytes(StandardCharsets.UTF_8)
        );
        when(documentParserService.parse(eq("runbook.exe"), eq("application/octet-stream"), any(byte[].class)))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv 格式的文档"));

        assertThatThrownBy(() -> service.upload("Payment Runbook", "SRE", file))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv 格式的文档");
    }
}