package com.workpilot.module.agent;

import com.workpilot.service.impl.AgentChatAttachmentService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.parser.DocumentParserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AgentChatAttachmentService 单元测试：验证聊天附件错误会转换成用户可读提示。 */
class AgentChatAttachmentServiceTest {
    private final ObjectStorageService objectStorageService = mock(ObjectStorageService.class);
    private final DocumentParserService documentParserService = mock(DocumentParserService.class);
    private final AgentChatAttachmentService service = new AgentChatAttachmentService(
            objectStorageService,
            documentParserService
    );

    @Test
    void parseAndStoreRejectsEmptyAttachmentWithFileName() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "empty.txt",
                "text/plain",
                new byte[0]
        );

        assertThatThrownBy(() -> service.parseAndStore(List.of(file)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("附件 empty.txt 为空，请重新选择文件");

        verify(documentParserService, never()).parse(any(), any(), any());
        verify(objectStorageService, never()).upload(any(), any(), any());
    }

    @Test
    void parseAndStoreConvertsUnsupportedFormatReason() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "photo.png",
                "image/png",
                "fake-image".getBytes()
        );
        when(documentParserService.parse(eq("photo.png"), eq("image/png"), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv 格式的文档"));

        assertThatThrownBy(() -> service.parseAndStore(List.of(file)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("附件 photo.png 格式暂不支持，当前仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv");

        verify(objectStorageService, never()).upload(any(), any(), any());
    }
}
