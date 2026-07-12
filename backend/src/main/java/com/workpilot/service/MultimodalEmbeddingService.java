package com.workpilot.service;

import java.util.List;

/**
 * 多模态 embedding 服务：把图片或文本编码到同一个图文对齐向量空间。
 */
public interface MultimodalEmbeddingService {
    /**
     * 为图片生成图文对齐 image embedding。
     *
     * @param fileName    文件名
     * @param contentType MIME 类型
     * @param content     图片字节
     * @return 向量结果；不可用时返回 failed/skipped 状态
     */
    MultimodalEmbeddingResult embedImage(String fileName, String contentType, byte[] content);

    /**
     * 为文本生成图文对齐 text embedding，用于文搜图等跨模态检索。
     *
     * @param text 查询文本
     * @return 向量结果；不可用时返回 failed/skipped 状态
     */
    MultimodalEmbeddingResult embedText(String text);

    /**
     * 多模态 embedding 结果。
     */
    record MultimodalEmbeddingResult(String status, List<Float> vector, String errorMessage) {
        /** 构建成功向量结果。 */
        public static MultimodalEmbeddingResult ready(List<Float> vector) {
            return new MultimodalEmbeddingResult("ready", vector == null ? List.of() : vector, "");
        }

        /** 构建跳过结果。 */
        public static MultimodalEmbeddingResult skipped() {
            return new MultimodalEmbeddingResult("skipped", List.of(), "");
        }

        /** 构建失败结果。 */
        public static MultimodalEmbeddingResult failed(String errorMessage) {
            return new MultimodalEmbeddingResult("failed", List.of(), errorMessage == null ? "" : errorMessage);
        }

        /** 判断当前结果是否包含可写入向量库的向量。 */
        public boolean hasVector() {
            return vector != null && !vector.isEmpty();
        }
    }
}
