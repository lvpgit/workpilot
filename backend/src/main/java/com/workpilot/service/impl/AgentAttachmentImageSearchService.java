package com.workpilot.service.impl;

import com.workpilot.pojo.dto.AgentImageSearchRequest;
import com.workpilot.pojo.vo.AgentImageSearchResultResponse;
import com.workpilot.service.MultimodalEmbeddingService;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

/**
 * Agent 图片资源检索服务：把文本查询转为多模态向量，并检索已索引的图片/PDF 页面图/视频帧。
 */
@Service
public class AgentAttachmentImageSearchService {
    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;

    private final MultimodalEmbeddingService embeddingService;
    private final MultimodalAssetVectorStoreService vectorStoreService;

    public AgentAttachmentImageSearchService(
            MultimodalEmbeddingService embeddingService,
            MultimodalAssetVectorStoreService vectorStoreService
    ) {
        this.embeddingService = embeddingService;
        this.vectorStoreService = vectorStoreService;
    }

    /**
     * 执行文搜图检索，结果只包含当前登录用户拥有的图片资源。
     *
     * @param request         检索请求
     * @param currentUsername 当前登录用户
     * @return 图片资源检索结果
     */
    public List<AgentImageSearchResultResponse> search(AgentImageSearchRequest request, String currentUsername) {
        String query = requireQuery(request);
        String ownerUsername = requireUsername(currentUsername);
        int limit = normalizeLimit(request == null ? null : request.limit());

        MultimodalEmbeddingService.MultimodalEmbeddingResult embedding = embeddingService.embedText(query);
        if (!embedding.hasVector()) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "多模态文本向量生成不可用：" + embedding.errorMessage());
        }
        return vectorStoreService.searchImageAssets(
                embedding.vector(),
                ownerUsername,
                request == null ? null : request.conversationId(),
                limit
        );
    }

    /** 读取并校验查询文本。 */
    private String requireQuery(AgentImageSearchRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "检索问题不能为空");
        }
        return request.query().strip();
    }

    /** 读取并校验当前登录用户。 */
    private String requireUsername(String currentUsername) {
        if (currentUsername == null || currentUsername.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "当前用户不能为空");
        }
        return currentUsername.strip();
    }

    /** 归一化返回数量，避免调试接口一次拉取过多结果。 */
    private int normalizeLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        return Math.min(Math.max(limit, 1), MAX_LIMIT);
    }
}
