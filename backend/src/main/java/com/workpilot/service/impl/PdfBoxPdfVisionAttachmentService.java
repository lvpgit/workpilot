package com.workpilot.service.impl;

import com.workpilot.config.OcrProperties;
import com.workpilot.service.PdfVisionAttachmentService;
import com.workpilot.service.VideoProcessingService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PDFBox PDF 视觉附件实现：低文本页或包含显著图片的页会渲染成 PNG，作为派生图片交给 Vision LLM。
 */
@Slf4j
@Service
public class PdfBoxPdfVisionAttachmentService implements PdfVisionAttachmentService {
    private static final String PDF_PAGE_IMAGE_CONTENT_TYPE = "image/png";
    private static final String PDF_PAGE_VISION_SOURCE = "pdf_page_vision";

    private final OcrProperties ocrProperties;

    public PdfBoxPdfVisionAttachmentService(OcrProperties ocrProperties) {
        this.ocrProperties = ocrProperties;
    }

    /**
     * 从 PDF 中提取需要视觉理解的页面图片；失败时返回空列表，不阻断附件解析主流程。
     */
    @Override
    public List<VideoProcessingService.DerivedResource> extractVisionPages(String fileName, String contentType, byte[] content) {
        if (!isSupportedPdf(fileName, contentType) || content == null || content.length == 0) {
            return List.of();
        }
        try (PDDocument document = PDDocument.load(content)) {
            PDFRenderer renderer = new PDFRenderer(document);
            List<VideoProcessingService.DerivedResource> resources = new ArrayList<>();
            int pageCount = document.getNumberOfPages();
            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                if (resources.size() >= ocrProperties.pdfMaxVisionPages()) {
                    log.info("PDF Vision 页提取达到上限，fileName={}，maxVisionPages={}", fileName, ocrProperties.pdfMaxVisionPages());
                    break;
                }
                PDPage page = document.getPage(pageNumber - 1);
                String pageText = extractPageText(document, pageNumber);
                double imageAreaRatio = significantImageAreaRatio(page);
                boolean lowTextPage = pageText.length() < ocrProperties.pdfPageMinTextChars();
                boolean significantImagePage = imageAreaRatio >= ocrProperties.pdfSignificantImageAreaRatio();
                if (!lowTextPage && !significantImagePage) {
                    continue;
                }

                byte[] imageBytes = renderPageToPng(renderer, pageNumber);
                resources.add(new VideoProcessingService.DerivedResource(
                        safeFileName(fileName) + ".page-" + String.format("%03d", pageNumber) + ".png",
                        PDF_PAGE_IMAGE_CONTENT_TYPE,
                        "image",
                        PDF_PAGE_VISION_SOURCE,
                        pageNumber,
                        0D,
                        imageBytes
                ));
                log.info(
                        "PDF 页面加入 Vision 派生图片，fileName={}，pageNumber={}，lowText={}，imageAreaRatio={}，bytes={}",
                        fileName,
                        pageNumber,
                        lowTextPage,
                        String.format(Locale.ROOT, "%.4f", imageAreaRatio),
                        imageBytes.length
                );
            }
            return List.copyOf(resources);
        } catch (IOException | RuntimeException error) {
            log.warn("PDF Vision 派生图片提取失败，fileName={}，异常类型={}", fileName, error.getClass().getSimpleName(), error);
            return List.of();
        }
    }

    /** 判断当前文件是否为 PDF。 */
    private boolean isSupportedPdf(String fileName, String contentType) {
        String normalizedName = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        return normalizedName.endsWith(".pdf") || "application/pdf".equalsIgnoreCase(contentType);
    }

    /** 使用 PDFTextStripper 提取指定页文本，用于判断是否是低文本页。 */
    private String extractPageText(PDDocument document, int pageNumber) throws IOException {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        String text = stripper.getText(document);
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[ \t]+", " ")
                .trim();
    }

    /** 计算页面内图片绘制面积占页面面积的比例，用于过滤 logo、水印这类小图。 */
    private double significantImageAreaRatio(PDPage page) throws IOException {
        PDRectangle mediaBox = page.getMediaBox();
        double pageArea = Math.max(mediaBox.getWidth() * mediaBox.getHeight(), 1D);
        ImageAreaCollector collector = new ImageAreaCollector(page);
        collector.processPage(page);
        return collector.imageArea() / pageArea;
    }

    /** 将指定 PDF 页渲染成 PNG 字节，作为 Vision 图片输入。 */
    private byte[] renderPageToPng(PDFRenderer renderer, int pageNumber) throws IOException {
        BufferedImage image = renderer.renderImageWithDPI(pageNumber - 1, ocrProperties.pdfRenderDpi());
        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", outputStream);
            return outputStream.toByteArray();
        }
    }

    /** 将原始 PDF 文件名转换为派生图片文件名片段。 */
    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "document.pdf";
        }
        String normalized = fileName.replace("\\", "/");
        return normalized.substring(normalized.lastIndexOf('/') + 1)
                .replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /** PDF 图片面积收集器：监听页面 image draw 操作，并按当前变换矩阵估算绘制面积。 */
    private static final class ImageAreaCollector extends PDFGraphicsStreamEngine {
        private double imageArea;
        private Point2D currentPoint = new Point2D.Float();

        ImageAreaCollector(PDPage page) {
            super(page);
        }

        /** 返回页面所有图片绘制面积的累计值。 */
        double imageArea() {
            return imageArea;
        }

        /** 记录图片在页面上的绘制面积。 */
        @Override
        public void drawImage(PDImage pdImage) {
            Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
            Point2D p0 = ctm.transformPoint(0, 0);
            Point2D p1 = ctm.transformPoint(1, 0);
            Point2D p2 = ctm.transformPoint(0, 1);
            double width = p0.distance(p1);
            double height = p0.distance(p2);
            imageArea += Math.abs(width * height);
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        }

        @Override
        public void clip(int windingRule) {
        }

        @Override
        public void moveTo(float x, float y) {
            currentPoint = new Point2D.Float(x, y);
        }

        @Override
        public void lineTo(float x, float y) {
            currentPoint = new Point2D.Float(x, y);
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            currentPoint = new Point2D.Float(x3, y3);
        }

        @Override
        public Point2D getCurrentPoint() {
            return currentPoint;
        }

        @Override
        public void closePath() {
        }

        @Override
        public void endPath() {
        }

        @Override
        public void strokePath() {
        }

        @Override
        public void fillPath(int windingRule) {
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
        }

        @Override
        public void shadingFill(COSName shadingName) {
        }
    }
}