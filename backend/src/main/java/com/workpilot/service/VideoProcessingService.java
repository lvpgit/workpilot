package com.workpilot.service;

import java.util.List;

/**
 * 视频处理服务：负责从视频附件中提取可供 Agent 使用的文本上下文和派生资源，失败时返回结构化状态而不阻塞对话。
 */
public interface VideoProcessingService {
    /**
     * 处理视频附件，第一版会尝试抽取音频、关键帧，并复用 ASR 转写。
     *
     * @param fileName    原始文件名
     * @param contentType MIME 类型
     * @param content     视频字节内容
     * @return 视频处理结果和状态
     */
    VideoResult process(String fileName, String contentType, byte[] content);

    /** 视频派生资源：包含资源字节和元数据，调用方负责上传并转成 Agent 派生附件。 */
    record DerivedResource(
            String fileName,
            String contentType,
            String modality,
            String source,
            int index,
            double timestampSeconds,
            byte[] content
    ) {
        public DerivedResource {
            fileName = fileName == null ? "" : fileName;
            contentType = contentType == null ? "UNKNOWN" : contentType;
            modality = modality == null || modality.isBlank() ? "unknown" : modality;
            source = source == null ? "" : source;
            index = Math.max(index, 0);
            timestampSeconds = Math.max(timestampSeconds, 0D);
            content = content == null ? new byte[0] : content.clone();
        }
    }

    /** 视频处理结果，text 会拼入本轮 Agent 附件上下文，derivedResources 用于传递关键帧等派生资源。 */
    record VideoResult(String text, String status, String errorMessage, List<DerivedResource> derivedResources) {
        public VideoResult {
            text = text == null ? "" : text.trim();
            status = status == null || status.isBlank() ? "video_ready" : status;
            errorMessage = errorMessage == null ? "" : errorMessage;
            derivedResources = derivedResources == null ? List.of() : List.copyOf(derivedResources);
        }

        /** 视频已接收但尚未得到可用转写内容。 */
        public static VideoResult received(String text) {
            return new VideoResult(text, "video_ready", "", List.of());
        }

        /** 视频已接收，并带有关键帧等派生资源。 */
        public static VideoResult received(String text, List<DerivedResource> derivedResources) {
            return new VideoResult(text, "video_ready", "", derivedResources);
        }

        /** 视频音频轨道已成功转写。 */
        public static VideoResult transcribed(String text) {
            return new VideoResult(text, "video_audio_transcribed", "", List.of());
        }

        /** 视频音频轨道已成功转写，并带有关键帧等派生资源。 */
        public static VideoResult transcribed(String text, List<DerivedResource> derivedResources) {
            return new VideoResult(text, "video_audio_transcribed", "", derivedResources);
        }

        /** 视频已处理，但未得到有效语音文本。 */
        public static VideoResult empty(String text) {
            return new VideoResult(text, "video_audio_empty", "", List.of());
        }

        /** 视频已处理，但未得到有效语音文本，同时带有关键帧等派生资源。 */
        public static VideoResult empty(String text, List<DerivedResource> derivedResources) {
            return new VideoResult(text, "video_audio_empty", "", derivedResources);
        }

        /** 视频处理失败，但不阻塞本轮 Agent 继续运行。 */
        public static VideoResult failed(String text, String message) {
            return new VideoResult(text, "video_audio_failed", message, List.of());
        }

        /** 视频处理失败，但保留已成功提取的派生资源。 */
        public static VideoResult failed(String text, String message, List<DerivedResource> derivedResources) {
            return new VideoResult(text, "video_audio_failed", message, derivedResources);
        }
    }
}