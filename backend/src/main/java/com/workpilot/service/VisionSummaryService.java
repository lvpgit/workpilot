package com.workpilot.service;

/**
 * 视觉摘要服务：把图片类附件转换为可展示、可检索、可导入知识库的文本摘要。
 */
public interface VisionSummaryService {
    /**
     * 为图片、PDF 页面图或视频关键帧生成视觉摘要；失败时应返回 failed 结果而不是阻断主流程。
     */
    VisionSummaryResult summarize(
            String fileName,
            String contentType,
            byte[] content,
            String source,
            int index,
            Double timestampSeconds
    );

    /** 视觉摘要结果，text 为空时表示未得到可用摘要。 */
    record VisionSummaryResult(String text, String status, String errorMessage) {
        public VisionSummaryResult {
            text = text == null ? "" : text.trim();
            status = status == null || status.isBlank() ? "vision_summary_ready" : status;
            errorMessage = errorMessage == null ? "" : errorMessage;
        }

        /** 未启用或不适合处理时返回跳过状态。 */
        public static VisionSummaryResult skipped() {
            return new VisionSummaryResult("", "vision_summary_skipped", "");
        }

        /** 成功生成视觉摘要。 */
        public static VisionSummaryResult ready(String text) {
            return new VisionSummaryResult(text, "vision_summary_ready", "");
        }

        /** 视觉摘要生成成功但内容为空。 */
        public static VisionSummaryResult empty() {
            return new VisionSummaryResult("", "vision_summary_empty", "");
        }

        /** 视觉摘要生成失败，但不阻断附件处理。 */
        public static VisionSummaryResult failed(String message) {
            return new VisionSummaryResult("", "vision_summary_failed", message);
        }
    }
}
