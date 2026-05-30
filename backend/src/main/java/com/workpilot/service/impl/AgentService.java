package com.workpilot.service.impl;

import com.workpilot.config.RagProperties;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.pojo.vo.KnowledgeSearchResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Agent 业务编排层：调用 AI 服务并记录一次运行结果。
 */
@Service
@Slf4j
public class AgentService {
    private static final String STATUS_COMPLETED = "COMPLETED";

    private final AgentClient agentClient;
    private final AgentRunMapper agentRunMapper;
    private final AuditLogService auditLogService;
    private final KnowledgeSearchService knowledgeSearchService;
    private final RagProperties ragProperties;

    // 构造器注入使依赖明确且便于单元测试。
    public AgentService(AgentClient agentClient,
                        AgentRunMapper agentRunMapper,
                        AuditLogService auditLogService,
                        KnowledgeSearchService knowledgeSearchService,
                        RagProperties ragProperties) {
        this.agentClient = agentClient;
        this.agentRunMapper = agentRunMapper;
        this.auditLogService = auditLogService;
        this.knowledgeSearchService = knowledgeSearchService;
        this.ragProperties = ragProperties;
    }

    public AgentChatResponse chat(AgentChatRequest request) {
        log.info("agent 请求参数: {}", request);
        List<KnowledgeSearchResult> knowledgeContext = searchKnowledge(request.message());  // 搜索知识（rag检索）

        AgentChatResponse response = agentClient.chat(request, knowledgeContext);  // 调用agent服务（传递用户问题 + rag检索结果）

        List<String> citations = buildCitations(knowledgeContext, response.citations());
        AgentChatResponse responseWithKnowledgeCitations = new AgentChatResponse(
                response.conversationId(),
                response.answer(),
                response.steps(),
                citations,
                response.ticketSuggested()
        );
        // 将本次对话的关键结果落库，便于后续审计与追踪。

        AgentRun param = AgentRun.builder()
                .conversationId(request.conversationId())
                .userMessage(request.message())
                .finalAnswer(responseWithKnowledgeCitations.answer())
                .status(STATUS_COMPLETED)
                .build();
        agentRunMapper.insert(param);

        auditLogService.record(
                "Agent 对话",
                "Agent 运行记录",
                String.valueOf(param.getId()),
                "Agent 对话完成，会话 ID：%s".formatted(request.conversationId())
        );
        return responseWithKnowledgeCitations;
    }

    private List<KnowledgeSearchResult> searchKnowledge(String message) {
        if (ragProperties.searchInAiService()) {
            log.info("RAG 检索位置：ai-service");
            return List.of();
        }
        try {
            log.info("RAG 检索位置：backend");
            return knowledgeSearchService.search(message);
        } catch (RuntimeException e) {
            log.warn("知识库检索失败，本次 Agent 对话不携带知识上下文", e);
            return List.of();
        }
    }

    private List<String> buildCitations(List<KnowledgeSearchResult> knowledgeContext, List<String> fallbackCitations) {
        if (knowledgeContext == null || knowledgeContext.isEmpty()) {
            return fallbackCitations;
        }
        return knowledgeContext.stream()
                .map(this::formatCitation)
                .toList();
    }

    private String formatCitation(KnowledgeSearchResult result) {
        String score = result.score() == null ? "unknown" : "%.4f".formatted(result.score());
        return "knowledge://document/%s/chunk/%s?score=%s&title=%s&fileName=%s&preview=%s"
                .formatted(
                        result.documentId(),
                        result.chunkId(),
                        encode(score),
                        encode(result.documentTitle()),
                        encode(result.fileName()),
                        encode(contentPreview(result.content()))
                );
    }

    private String contentPreview(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String normalized = content.replaceAll("\\s+", " ").trim();
        return normalized.length() > 120 ? normalized.substring(0, 120) + "..." : normalized;
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
