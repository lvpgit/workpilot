package com.workpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 视频处理配置：控制聊天视频附件是否启用 ffmpeg 抽音频、抽关键帧以及是否保留调试文件。
 */
@ConfigurationProperties(prefix = "workpilot.video-processing")
public record VideoProcessingProperties(
        boolean enabled,
        String ffmpegCommand,
        int timeoutSeconds,
        boolean keepExtractedAudio,
        String extractedAudioDir,
        boolean extractFrames,
        int frameIntervalSeconds,
        int maxFrames,
        boolean keepExtractedFrames,
        String extractedFrameDir
) {
    public VideoProcessingProperties {
        ffmpegCommand = ffmpegCommand == null || ffmpegCommand.isBlank() ? "ffmpeg" : ffmpegCommand;
        timeoutSeconds = timeoutSeconds <= 0 ? 30 : timeoutSeconds;
        extractedAudioDir = extractedAudioDir == null || extractedAudioDir.isBlank() ? "uploads/video-audio-debug" : extractedAudioDir;
        frameIntervalSeconds = frameIntervalSeconds <= 0 ? 5 : frameIntervalSeconds;
        maxFrames = maxFrames <= 0 ? 6 : maxFrames;
        extractedFrameDir = extractedFrameDir == null || extractedFrameDir.isBlank() ? "uploads/video-frame-debug" : extractedFrameDir;
    }
}