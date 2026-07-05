package com.workpilot.module.agent;

import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.service.impl.AgentChatAttachmentService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.OcrService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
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
    private final OcrService ocrService = mock(OcrService.class);
    private final AgentChatAttachmentService service = new AgentChatAttachmentService(
            objectStorageService,
            documentParserService,
            ocrService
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
        verify(ocrService, never()).extractText(any(), any(), any());
        verify(objectStorageService, never()).upload(any(), any(), any());
    }

    @Test
    void parseAndStoreAcceptsImageAttachmentWithoutTextParsing() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "photo.png",
                "image/png",
                "fake-image".getBytes()
        );
        when(ocrService.extractText(eq("photo.png"), eq("image/png"), any()))
                .thenReturn(OcrService.OcrResult.skipped());

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        assertThat(attachments).hasSize(1);
        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.fileName()).isEqualTo("photo.png");
        assertThat(attachment.contentType()).isEqualTo("image/png");
        assertThat(attachment.modality()).isEqualTo("image");
        assertThat(attachment.contentText()).isEmpty();
        assertThat(attachment.charCount()).isZero();
        assertThat(attachment.truncated()).isFalse();
        assertThat(attachment.status()).isEqualTo("image_ready");
        assertThat(attachment.errorMessage()).isEmpty();
        verify(documentParserService, never()).parse(any(), any(), any());
        verify(ocrService).extractText(eq("photo.png"), eq("image/png"), aryEq("fake-image".getBytes()));
        verify(objectStorageService).upload(any(), aryEq("fake-image".getBytes()), eq("image/png"));
    }

    @Test
    void parseAndStoreKeepsOcrTextForImageAttachment() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "screen.jpg",
                "image/jpeg",
                "fake-image".getBytes()
        );
        when(ocrService.extractText(eq("screen.jpg"), eq("image/jpeg"), any()))
                .thenReturn(OcrService.OcrResult.ready("Error 401 Unauthorized"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.contentText()).isEqualTo("Error 401 Unauthorized");
        assertThat(attachment.charCount()).isEqualTo("Error 401 Unauthorized".length());
        assertThat(attachment.status()).isEqualTo("image_ocr_ready");
        assertThat(attachment.errorMessage()).isEmpty();
    }

    @Test
    void parseAndStoreAllowsImageAttachmentWhenOcrReturnsEmpty() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "blank.jpg",
                "image/jpeg",
                "fake-image".getBytes()
        );
        when(ocrService.extractText(eq("blank.jpg"), eq("image/jpeg"), any()))
                .thenReturn(OcrService.OcrResult.empty());

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.contentText()).isEmpty();
        assertThat(attachment.status()).isEqualTo("image_ocr_empty");
        assertThat(attachment.errorMessage()).isEmpty();
    }

    @Test
    void parseAndStoreAllowsImageAttachmentWhenOcrFails() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "broken.jpg",
                "image/jpeg",
                "fake-image".getBytes()
        );
        when(ocrService.extractText(eq("broken.jpg"), eq("image/jpeg"), any()))
                .thenReturn(OcrService.OcrResult.failed("OCR 识别失败，仍将按图片附件处理"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.contentText()).isEmpty();
        assertThat(attachment.status()).isEqualTo("image_ocr_failed");
        assertThat(attachment.errorMessage()).contains("OCR 识别失败");
    }

    @Test
    void parseAndStoreUploadsTextAttachmentWithOriginalMimeType() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "note.txt",
                "text/plain",
                "hello".getBytes()
        );
        when(documentParserService.parse(eq("note.txt"), eq("text/plain"), any()))
                .thenReturn(new ParsedDocument("TEXT", "hello"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        assertThat(attachments).hasSize(1);
        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.fileName()).isEqualTo("note.txt");
        assertThat(attachment.contentType()).isEqualTo("TEXT");
        assertThat(attachment.modality()).isEqualTo("text");
        assertThat(attachment.status()).isEqualTo("parsed");
        assertThat(attachment.contentText()).isEqualTo("hello");
        verify(objectStorageService).upload(any(), aryEq("hello".getBytes()), eq("text/plain"));
        verify(ocrService, never()).extractText(any(), any(), any());
    }

    @Test
    void parseAndStoreConvertsUnsupportedFormatReason() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "archive.zip",
                "application/zip",
                "fake-zip".getBytes()
        );
        when(documentParserService.parse(eq("archive.zip"), eq("application/zip"), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv 格式的文档"));

        assertThatThrownBy(() -> service.parseAndStore(List.of(file)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("附件 archive.zip 格式暂不支持，当前仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv、.png、.jpg、.jpeg、.webp");

        verify(objectStorageService, never()).upload(any(), any(), any());
    }
}