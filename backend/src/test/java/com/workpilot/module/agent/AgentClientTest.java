package com.workpilot.module.agent;

import com.sun.net.httpserver.HttpServer;
import com.workpilot.config.AiServiceProperties;
import com.workpilot.config.ThirdPartyClientConfig;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.service.impl.AgentClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.POST;

class AgentClientTest {
    @Test
    void chatSendsConversationIdToAiService() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai-service");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AgentClient client = new AgentClient(builder.build());

        server.expect(once(), requestTo("http://ai-service/agent/chat"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "conversation_id": "conv-001",
                          "message": "hello"
                        }
                        """))
                .andRespond(withSuccess("""
                        {
                          "conversation_id": "conv-001",
                          "answer": "ok",
                          "steps": [],
                          "citations": [],
                          "ticket_suggested": false
                        }
                        """, MediaType.APPLICATION_JSON));

        AgentChatResponse response = client.chat(new AgentChatRequest("conv-001", "hello"));

        assertThat(response.conversationId()).isEqualTo("conv-001");
        assertThat(response.answer()).isEqualTo("ok");
        server.verify();
    }

    @Test
    void deleteCheckpointCallsAiServiceCheckpointEndpoint() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai-service");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AgentClient client = new AgentClient(builder.build());

        server.expect(once(), requestTo("http://ai-service/agent/checkpoints/conv-001"))
                .andExpect(method(DELETE))
                .andRespond(withSuccess("""
                        {
                          "conversation_id": "conv-001",
                          "deleted": true
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.deleteCheckpoint("conv-001")).isTrue();
        server.verify();
    }

    @Test
    void configuredAiServiceClientUsesHttp11WithoutH2cUpgrade() throws Exception {
        AtomicReference<String> upgradeHeader = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/agent/chat", exchange -> {
            upgradeHeader.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                    {
                      "conversation_id": "conv-001",
                      "answer": "ok",
                      "steps": [],
                      "citations": [],
                      "ticket_suggested": false
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            ThirdPartyClientConfig config = new ThirdPartyClientConfig();
            RestClient restClient = config.aiServiceRestClient(
                    new AiServiceProperties("http://localhost:" + server.getAddress().getPort())
            );

            AgentChatResponse response = new AgentClient(restClient)
                    .chat(new AgentChatRequest("conv-001", "hello"));

            assertThat(response.answer()).isEqualTo("ok");
            assertThat(upgradeHeader.get()).isNull();
            assertThat(requestBody.get()).contains("\"conversation_id\":\"conv-001\"");
        } finally {
            server.stop(0);
        }
    }
}
