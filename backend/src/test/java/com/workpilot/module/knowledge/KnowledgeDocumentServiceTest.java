package com.workpilot.module.knowledge;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.KnowledgeChunkService;
import com.workpilot.service.impl.KnowledgeDocumentService;
import com.workpilot.service.impl.KnowledgeIndexService;
import com.workpilot.service.impl.ObjectStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.mock.web.MockMultipartFile;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class KnowledgeDocumentServiceTest {
    @Mock
    private KnowledgeDocumentMapper mapper;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private ObjectStorageService objectStorageService;

    @Mock
    private KnowledgeChunkService knowledgeChunkService;

    @Mock
    private KnowledgeIndexService knowledgeIndexService;

    @InjectMocks
    private KnowledgeDocumentService service;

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
    void uploadStoresFileAndParsedDocument() {
        doAnswer(invocation -> {
            KnowledgeDocument param = invocation.getArgument(0);
            param.setId(10L);
            return null;
        }).when(mapper).insert(any(KnowledgeDocument.class));
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "runbook.md",
                "text/markdown",
                "# Payment Runbook".getBytes(StandardCharsets.UTF_8)
        );

        Long id = service.upload("Payment Runbook", "SRE", file);

        assertThat(id).isEqualTo(10L);
        verify(objectStorageService).upload(any(String.class), eq("# Payment Runbook".getBytes(StandardCharsets.UTF_8)), eq("text/markdown"));
        verify(auditLogService).record(
                eq("知识文档上传"),
                eq("知识文档"),
                eq("10"),
                eq("上传知识文档：Payment Runbook")
        );
        verify(knowledgeChunkService).chunk(any(KnowledgeDocument.class));
        verify(auditLogService).record(
                eq("知识文档分片"),
                eq("知识文档"),
                eq("10"),
                eq("分片知识文档：Payment Runbook")
        );
        verify(knowledgeIndexService).index(10L);
    }

    @Test
    void uploadRejectsUnsupportedFileType() {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "runbook.pdf",
                "application/pdf",
                "content".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> service.upload("Payment Runbook", "SRE", file))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("仅支持.txt和.md格式的文档");
    }
}
