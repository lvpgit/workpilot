package com.workpilot.module.agent;

import java.util.List;

public record AgentChatResponse(
        String conversationId,
        String answer,
        List<String> steps,
        List<String> citations,
        boolean ticketSuggested
) {
}

