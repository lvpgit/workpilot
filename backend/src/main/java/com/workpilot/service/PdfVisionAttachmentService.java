package com.workpilot.service;

import java.util.List;

/**
 * PDF 视觉附件服务：从 PDF 中挑选需要 Vision 理解的页面，并输出可上传的派生图片资源。
 */
public interface PdfVisionAttachmentService {
    /**
     * 按页分析 PDF，低文本页或包含显著图片的页面会渲染为派生图片。
     *
     * @param fileName    原始文件名
     * @param contentType MIME 类型
     * @param content     PDF 字节内容
     * @return 可上传到对象存储并传给 ai-service 的派生图片资源
     */
    List<VideoProcessingService.DerivedResource> extractVisionPages(String fileName, String contentType, byte[] content);
}