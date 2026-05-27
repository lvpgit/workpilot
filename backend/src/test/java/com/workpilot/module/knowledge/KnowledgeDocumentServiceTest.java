package com.workpilot.module.knowledge;

import com.workpilot.mapper.KnowledgeDocumentMapper;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.service.AuditLogService;
import com.workpilot.service.KnowledgeDocumentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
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
                eq("KNOWLEDGE_DOCUMENT_CREATED"),
                eq("KNOWLEDGE_DOCUMENT"),
                eq("9"),
                eq("Created knowledge document: Payment Runbook")
        );
    }
}
