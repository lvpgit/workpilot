package com.workpilot.module.agent;

import com.workpilot.pojo.dto.AgentChatAttachment;
import com.workpilot.service.impl.AgentChatAttachmentService;
import com.workpilot.service.impl.ObjectStorageService;
import com.workpilot.service.AsrService;
import com.workpilot.service.OcrService;
import com.workpilot.service.PdfVisionAttachmentService;
import com.workpilot.service.VideoProcessingService;
import com.workpilot.service.VisionSummaryService;
import com.workpilot.service.parser.DocumentParserService;
import com.workpilot.service.parser.ParsedDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AgentChatAttachmentService 单元测试：验证聊天附件错误会转换成用户可读提示。 */
class AgentChatAttachmentServiceTest {
    private final ObjectStorageService objectStorageService = mock(ObjectStorageService.class);
    private final DocumentParserService documentParserService = mock(DocumentParserService.class);
    private final OcrService ocrService = mock(OcrService.class);
    private final AsrService asrService = mock(AsrService.class);
    private final VideoProcessingService videoProcessingService = mock(VideoProcessingService.class);
    private final PdfVisionAttachmentService pdfVisionAttachmentService = mock(PdfVisionAttachmentService.class);
    private final VisionSummaryService visionSummaryService = mock(VisionSummaryService.class);
    private final AgentChatAttachmentService service = new AgentChatAttachmentService(
            objectStorageService,
            documentParserService,
            ocrService,
            asrService,
            videoProcessingService,
            pdfVisionAttachmentService,
            visionSummaryService
    );

    @BeforeEach
    void setUpVisionSummaryDefault() {
        when(visionSummaryService.summarize(any(), any(), any(), any(), anyInt(), nullable(Double.class)))
                .thenReturn(VisionSummaryService.VisionSummaryResult.skipped());
    }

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
        verify(asrService, never()).transcribe(any(), any(), any());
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
        verify(asrService, never()).transcribe(any(), any(), any());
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
    void parseAndStoreKeepsVisionSummaryForImageAttachment() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "chart.png",
                "image/png",
                "fake-image".getBytes()
        );
        when(ocrService.extractText(eq("chart.png"), eq("image/png"), any()))
                .thenReturn(OcrService.OcrResult.empty());
        when(visionSummaryService.summarize(eq("chart.png"), eq("image/png"), any(), eq("image_upload"), eq(0), nullable(Double.class)))
                .thenReturn(VisionSummaryService.VisionSummaryResult.ready("截图展示了系统错误提示"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.visionSummary()).isEqualTo("截图展示了系统错误提示");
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
        verify(asrService, never()).transcribe(any(), any(), any());
    }

    @Test
    void parseAndStoreKeepsAsrTranscriptForAudioAttachment() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "meeting.mp3",
                "audio/mpeg",
                "fake-audio".getBytes()
        );
        when(asrService.transcribe(eq("meeting.mp3"), eq("audio/mpeg"), any()))
                .thenReturn(AsrService.AsrResult.transcribed("会议讨论了系统升级风险"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.fileName()).isEqualTo("meeting.mp3");
        assertThat(attachment.contentType()).isEqualTo("audio/mpeg");
        assertThat(attachment.modality()).isEqualTo("audio");
        assertThat(attachment.contentText()).isEqualTo("会议讨论了系统升级风险");
        assertThat(attachment.charCount()).isEqualTo("会议讨论了系统升级风险".length());
        assertThat(attachment.status()).isEqualTo("audio_transcribed");
        assertThat(attachment.errorMessage()).isEmpty();
        verify(documentParserService, never()).parse(any(), any(), any());
        verify(ocrService, never()).extractText(any(), any(), any());
        verify(asrService).transcribe(eq("meeting.mp3"), eq("audio/mpeg"), aryEq("fake-audio".getBytes()));
        verify(objectStorageService).upload(any(), aryEq("fake-audio".getBytes()), eq("audio/mpeg"));
    }

    @Test
    void parseAndStoreAllowsAudioAttachmentWhenAsrReturnsEmpty() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "silent.wav",
                "audio/wav",
                "fake-audio".getBytes()
        );
        when(asrService.transcribe(eq("silent.wav"), eq("audio/wav"), any()))
                .thenReturn(AsrService.AsrResult.empty());

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.contentText()).isEmpty();
        assertThat(attachment.status()).isEqualTo("audio_transcript_empty");
        assertThat(attachment.errorMessage()).isEmpty();
    }

    @Test
    void parseAndStoreAllowsAudioAttachmentWhenAsrFails() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "broken.m4a",
                "audio/mp4",
                "fake-audio".getBytes()
        );
        when(asrService.transcribe(eq("broken.m4a"), eq("audio/mp4"), any()))
                .thenReturn(AsrService.AsrResult.failed("ASR 转写失败，仍将按音频附件处理"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.contentText()).isEmpty();
        assertThat(attachment.status()).isEqualTo("audio_transcript_failed");
        assertThat(attachment.errorMessage()).contains("ASR 转写失败");
    }

    @Test
    void parseAndStoreAcceptsVideoAttachmentWithProcessingResult() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "demo.mp4",
                "video/mp4",
                "fake-video".getBytes()
        );
        when(videoProcessingService.process(eq("demo.mp4"), eq("video/mp4"), any()))
                .thenReturn(VideoProcessingService.VideoResult.transcribed("视频音频转写：欢迎使用 WorkPilot"));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        assertThat(attachments).hasSize(1);
        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.fileName()).isEqualTo("demo.mp4");
        assertThat(attachment.contentType()).isEqualTo("video/mp4");
        assertThat(attachment.modality()).isEqualTo("video");
        assertThat(attachment.contentText()).contains("欢迎使用 WorkPilot");
        assertThat(attachment.charCount()).isEqualTo(attachment.contentText().length());
        assertThat(attachment.truncated()).isFalse();
        assertThat(attachment.status()).isEqualTo("video_audio_transcribed");
        assertThat(attachment.errorMessage()).isEmpty();
        verify(documentParserService, never()).parse(any(), any(), any());
        verify(ocrService, never()).extractText(any(), any(), any());
        verify(asrService, never()).transcribe(any(), any(), any());
        verify(videoProcessingService).process(eq("demo.mp4"), eq("video/mp4"), aryEq("fake-video".getBytes()));
        verify(objectStorageService).upload(any(), aryEq("fake-video".getBytes()), eq("video/mp4"));
    }
    @Test
    void parseAndStoreAddsPdfDerivedVisionPages() {
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "manual.pdf",
                "application/pdf",
                "fake-pdf".getBytes()
        );
        when(documentParserService.parse(eq("manual.pdf"), eq("application/pdf"), any()))
                .thenReturn(new ParsedDocument("PDF", "第 1 页\n文字说明"));
        when(pdfVisionAttachmentService.extractVisionPages(eq("manual.pdf"), eq("application/pdf"), any()))
                .thenReturn(List.of(new VideoProcessingService.DerivedResource(
                        "manual.pdf.page-001.png",
                        "image/png",
                        "image",
                        "pdf_page_vision",
                        1,
                        0D,
                        "fake-page-image".getBytes()
                )));

        List<AgentChatAttachment> attachments = service.parseAndStore(List.of(file));

        AgentChatAttachment attachment = attachments.get(0);
        assertThat(attachment.modality()).isEqualTo("document");
        assertThat(attachment.derivedAttachments()).hasSize(1);
        assertThat(attachment.derivedAttachments().get(0).source()).isEqualTo("pdf_page_vision");
        verify(pdfVisionAttachmentService).extractVisionPages(eq("manual.pdf"), eq("application/pdf"), aryEq("fake-pdf".getBytes()));
        verify(objectStorageService).upload(any(), aryEq("fake-page-image".getBytes()), eq("image/png"));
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
                .hasMessageContaining("附件 archive.zip 格式暂不支持，当前仅支持 .txt、.md、.pdf、.docx、.xlsx、.csv、.png、.jpg、.jpeg、.webp、.mp3、.wav、.m4a、.mp4、.webm、.mov、.avi");

        verify(objectStorageService, never()).upload(any(), any(), any());
    }
}
