package com.wjh.wakewise.core.ai;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.Optional;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OpenAI 兼容客户端测试（后端无单测、仅真端点冒烟；单机版用 MockWebServer
 * 补齐：请求形状、鉴权头、响应解析、失败降级）。
 */
public class OpenAiCompatibleChatClientTest {

    private MockWebServer server;
    private OpenAiCompatibleChatClient client;
    private LlmEndpoint endpoint;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        client = new OpenAiCompatibleChatClient(new OkHttpClient());
        endpoint = LlmEndpoint.of(server.url("/v1").toString(), "sk-test", "test-model");
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    public void chatsWithOpenAiShapeAndParsesFirstChoice() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"choices":[{"message":{"content":"明早中雨，建议提前到 6:55。"}}]}
                """));
        Optional<String> reply = client.chat("system-prompt", "user-prompt", endpoint);

        assertThat(reply).contains("明早中雨，建议提前到 6:55。");
        RecordedRequest recorded = server.takeRequest();
        // URL：base-url + /chat/completions；鉴权：Bearer key
        assertThat(recorded.getPath()).isEqualTo("/v1/chat/completions");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer sk-test");
        // 请求体与后端逐字段一致：model/messages 双角色/temperature 0.3/max_tokens 400/非流式
        String body = recorded.getBody().readUtf8();
        assertThat(body).contains("\"model\":\"test-model\"");
        assertThat(body).contains("\"role\":\"system\",\"content\":\"system-prompt\"");
        assertThat(body).contains("\"role\":\"user\",\"content\":\"user-prompt\"");
        assertThat(body).contains("\"temperature\":0.3").contains("\"max_tokens\":400")
                .contains("\"stream\":false");
    }

    @Test
    public void escapesSpecialCharactersInPrompt() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"));
        client.chat("含\"引号\"与\\反斜杠\n换行", "user", endpoint);

        String body = server.takeRequest().getBody().readUtf8();
        // 手写序列化的转义正确性：引号/反斜杠/换行不破坏 JSON 结构
        assertThat(body).contains("含\\\"引号\\\"与\\\\反斜杠\\n换行");
    }

    @Test
    public void incompleteEndpointShortCircuitsWithoutRequest() {
        assertThat(client.chat("s", "u", null)).isEmpty();
        assertThat(client.chat("s", "u", LlmEndpoint.of("", "sk", "m"))).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    public void serverErrorDegradesToEmpty() {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("{}"));
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
    }

    @Test
    public void malformedResponseDegradesToEmpty() {
        // choices 缺失 / content 为 null：均降级，模板兜底在上层
        server.enqueue(new MockResponse().setBody("{\"error\":{\"message\":\"bad key\"}}"));
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
        server.enqueue(new MockResponse().setBody("{\"choices\":[]}"));
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
        server.enqueue(new MockResponse().setBody("not json at all"));
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
    }

    @Test
    public void blankContentDegradesToEmpty() {
        server.enqueue(new MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"  \"}}]}"));
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
    }

    @Test
    public void connectionFailureDegradesToEmpty() throws IOException {
        server.shutdown(); // 端口已关：连接失败必须静默降级
        assertThat(client.chat("s", "u", endpoint)).isEmpty();
    }
}
