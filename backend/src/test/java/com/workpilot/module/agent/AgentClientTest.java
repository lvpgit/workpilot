package com.workpilot.module.agent;

import com.sun.net.httpserver.HttpServer;
import com.workpilot.config.AiServiceProperties;
import com.workpilot.config.ThirdPartyClientConfig;
import com.workpilot.pojo.dto.AgentChatRequest;
import com.workpilot.pojo.vo.AgentChatResponse;
import com.workpilot.service.impl.AgentClient;
import com.workpilot.service.impl.AgentClient.AgentStreamCompletedEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamDeltaEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamEventHandler;
import com.workpilot.service.impl.AgentClient.AgentStreamFailedEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamHumanInterruptEvent;
import com.workpilot.service.impl.AgentClient.AgentStreamStepEvent;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-Agent-Tool-Grant", "scope-test"))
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

        AgentChatResponse response = client.chat(new AgentChatRequest("conv-001", "hello"), "", "scope-test");

        assertThat(response.conversationId()).isEqualTo("conv-001");
        assertThat(response.answer()).isEqualTo("ok");
        server.verify();
    }

    @Test
    void streamChatParsesAiServiceSseEvents() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai-service");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AgentClient client = new AgentClient(builder.build());
        List<String> steps = new ArrayList<>();
        List<String> deltas = new ArrayList<>();
        AtomicReference<AgentStreamCompletedEvent> completed = new AtomicReference<>();
        AtomicReference<AgentStreamHumanInterruptEvent> humanInterrupt = new AtomicReference<>();

        server.expect(once(), requestTo("http://ai-service/agent/chat/stream"))
                .andExpect(method(POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-Agent-Tool-Grant", "scope-test"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "conversation_id": "conv-001",
                          "message": "hello"
                        }
                        """))
                .andRespond(withSuccess("""
                        event: step
                        data: {"type":"step","conversation_id":"conv-001","node":"call_llm","message":"生成回答"}

                        event: answer_delta
                        data: {"type":"answer_delta","conversation_id":"conv-001","delta":"你"}

                        event: answer_delta
                        data: {"type":"answer_delta","conversation_id":"conv-001","delta":"好"}

                        event: human_interrupt
                        data: {"type":"human_interrupt","conversation_id":"conv-001","interrupt_id":"interrupt-1","actionType":"create_ticket","toolCallId":"call-1","message":"是否创建工单？","payload":{"title":"支付失败"},"allowedDecisions":["approve","reject","edit"]}

                        event: completed
                        data: {"type":"completed","conversation_id":"conv-001","answer":"你好","steps":["生成回答"],"citations":[],"ticket_suggested":false}

                        """, MediaType.TEXT_EVENT_STREAM));

        client.streamChat(new AgentChatRequest("conv-001", "hello"), "", "scope-test", new AgentStreamEventHandler() {
            /** 收集 ai-service step 事件，便于断言 SSE 解析结果。 */
            @Override
            public void onStep(AgentStreamStepEvent event) {
                steps.add(event.message());
            }

            /** 收集 ai-service answer_delta 事件，便于断言增量顺序。 */
            @Override
            public void onAnswerDelta(AgentStreamDeltaEvent event) {
                deltas.add(event.delta());
            }

            /** 保存 ai-service completed 事件，便于断言最终响应。 */
            @Override
            public void onCompleted(AgentStreamCompletedEvent event) {
                completed.set(event);
            }

            /** 测试样例不应收到 failed 事件。 */
            @Override
            public void onFailed(AgentStreamFailedEvent event) {
                throw new AssertionError("不应收到 failed 事件");
            }

            /** 保存 ai-service human_interrupt 事件，便于断言人工确认载荷。 */
            @Override
            public void onHumanInterrupt(AgentStreamHumanInterruptEvent event) {
                humanInterrupt.set(event);
            }
        });

        assertThat(steps).containsExactly("生成回答");
        assertThat(deltas).containsExactly("你", "好");
        assertThat(completed.get().answer()).isEqualTo("你好");
        assertThat(completed.get().steps()).containsExactly("生成回答");
        assertThat(humanInterrupt.get().actionType()).isEqualTo("create_ticket");
        assertThat(humanInterrupt.get().payload()).containsEntry("title", "支付失败");
        assertThat(humanInterrupt.get().allowedDecisions()).containsExactly("approve", "reject", "edit");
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
    void streamResumePostsHumanDecisionToAiService() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai-service");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AgentClient client = new AgentClient(builder.build());
        AtomicReference<AgentStreamCompletedEvent> completed = new AtomicReference<>();

        server.expect(once(), requestTo("http://ai-service/agent/chat/resume/stream"))
                .andExpect(method(POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-Agent-Tool-Grant", "scope-test"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "conversation_id": "conv-001",
                          "resume": {
                            "type": "approve"
                          }
                        }
                        """))
                .andRespond(withSuccess("""
                        event: completed
                        data: {"type":"completed","conversation_id":"conv-001","answer":"已创建工单","steps":["执行已确认操作"],"citations":[],"ticket_suggested":false}

                        """, MediaType.TEXT_EVENT_STREAM));

        client.streamResume("conv-001", Map.of("type", "approve"), "scope-test", new AgentStreamEventHandler() {
            /** 测试样例不需要处理 step 事件。 */
            @Override
            public void onStep(AgentStreamStepEvent event) {
            }

            /** 测试样例不需要处理 answer_delta 事件。 */
            @Override
            public void onAnswerDelta(AgentStreamDeltaEvent event) {
            }

            /** 保存 ai-service completed 事件，便于断言 resume 结果。 */
            @Override
            public void onCompleted(AgentStreamCompletedEvent event) {
                completed.set(event);
            }

            /** 测试样例不应收到 failed 事件。 */
            @Override
            public void onFailed(AgentStreamFailedEvent event) {
                throw new AssertionError("不应收到 failed 事件");
            }
        });

        assertThat(completed.get().answer()).isEqualTo("已创建工单");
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
                    .chat(new AgentChatRequest("conv-001", "hello"), "", "scope-test");

            assertThat(response.answer()).isEqualTo("ok");
            assertThat(upgradeHeader.get()).isNull();
            assertThat(requestBody.get()).doesNotContain("scope-test");
            assertThat(requestBody.get()).contains("\"conversation_id\":\"conv-001\"");
        } finally {
            server.stop(0);
        }
    }
}
