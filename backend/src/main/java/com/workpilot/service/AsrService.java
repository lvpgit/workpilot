package com.workpilot.service;

/**
 * ASR 服务：负责从音频字节中转写文本，失败时返回结构化状态而不是阻塞 Agent 附件流程。
 */
public interface AsrService {
    /**
     * 从音频附件中转写文本。
     *
     * @param fileName    原始文件名
     * @param contentType MIME 类型
     * @param content     音频字节内容
     * @return ASR 转写结果和状态
     */
    AsrResult transcribe(String fileName, String contentType, byte[] content);

    /**
     * ASR 转写结果，status 用于前端展示，text 用于拼入本轮 Agent 附件上下文。
     */
    record AsrResult(String text, String status, String errorMessage) {
        public AsrResult {
            text = text == null ? "" : text.trim();
            status = status == null || status.isBlank() ? "audio_ready" : status;
            errorMessage = errorMessage == null ? "" : errorMessage;
        }

        /** ASR 未启用或不适用时，保持音频附件已接收状态。 */
        public static AsrResult skipped() {
            return new AsrResult("", "audio_ready", "");
        }

        /** ASR 成功转写出文本。 */
        public static AsrResult transcribed(String text) {
            return new AsrResult(text, "audio_transcribed", "");
        }

        /** ASR 正常执行但没有识别出有效语音文本。 */
        public static AsrResult empty() {
            return new AsrResult("", "audio_transcript_empty", "");
        }

        /** ASR 执行失败，但不阻塞本轮 Agent 继续运行。 */
        public static AsrResult failed(String message) {
            return new AsrResult("", "audio_transcript_failed", message);
        }
    }
}