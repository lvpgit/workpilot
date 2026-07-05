package com.workpilot.service;

/**
 * OCR 服务：负责从图片字节中提取文字，失败时返回结构化状态而不是抛出阻塞上传。
 */
public interface OcrService {
    /**
     * 从图片附件中提取文字。
     *
     * @param fileName    原始文件名
     * @param contentType MIME 类型
     * @param content     图片字节内容
     * @return OCR 识别结果和状态
     */
    OcrResult extractText(String fileName, String contentType, byte[] content);

    /**
     * OCR 识别结果，status 用于前端展示，text 用于拼入本轮 Agent 附件上下文。
     */
    record OcrResult(String text, String status, String errorMessage) {
        public OcrResult {
            text = text == null ? "" : text.trim();
            status = status == null || status.isBlank() ? "image_ready" : status;
            errorMessage = errorMessage == null ? "" : errorMessage;
        }

        /** OCR 未启用或不适用时，保持图片直传状态。 */
        public static OcrResult skipped() {
            return new OcrResult("", "image_ready", "");
        }

        /** OCR 成功识别出文字。 */
        public static OcrResult ready(String text) {
            return new OcrResult(text, "image_ocr_ready", "");
        }

        /** OCR 正常执行但没有识别出有效文字。 */
        public static OcrResult empty() {
            return new OcrResult("", "image_ocr_empty", "");
        }

        /** OCR 执行失败，但不阻塞图片附件继续作为 Vision 输入。 */
        public static OcrResult failed(String message) {
            return new OcrResult("", "image_ocr_failed", message);
        }
    }
}