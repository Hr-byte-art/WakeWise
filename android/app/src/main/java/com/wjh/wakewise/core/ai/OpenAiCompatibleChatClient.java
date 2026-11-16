package com.wjh.wakewise.core.ai;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * OpenAI 兼容 chat/completions 客户端（自 backend/ai 移植）：端点三元组
 * （base-url/api-key/model）按调用传入，任何 OpenAI 兼容服务
 * （DeepSeek / OpenAI / 通义 / Kimi 等）都能接。与 OpenMeteoClient 同款降级哲学：
 * 所有失败返回 Optional.empty()，由上层回落模板——"AI 可以失败，闹钟不能"。
 *
 * 单机版差异：RestClient → OkHttp、Jackson → Gson、core 层不记日志。
 * 紧超时（2s/5s）：LLM 在决策流程内被同步调用，必须快速失败；
 * 同步调用须在工作线程（WorkManager/executor）执行。
 */
public class OpenAiCompatibleChatClient implements LlmChatClient {

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient httpClient;

    public OpenAiCompatibleChatClient() {
        this(new OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用（MockWebServer 共享实例）。 */
    OpenAiCompatibleChatClient(OkHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public Optional<String> chat(String systemPrompt, String userPrompt, LlmEndpoint endpoint) {
        if (endpoint == null || !endpoint.complete()) {
            return Optional.empty();
        }
        try {
            // 请求体与后端逐字段一致：model/messages/temperature 0.3/max_tokens 400/非流式
            Map<String, Object> body = Map.of(
                    "model", endpoint.model(),
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)),
                    "temperature", 0.3,
                    "max_tokens", 400,
                    "stream", false);
            Request request = new Request.Builder()
                    .url(endpoint.baseUrl() + "/chat/completions")
                    .header("Authorization", "Bearer " + endpoint.apiKey())
                    .post(RequestBody.create(toJson(body), JSON))
                    .build();
            String response;
            try (Response resp = httpClient.newCall(request).execute()) {
                if (!resp.isSuccessful()) {
                    return Optional.empty();
                }
                try (ResponseBody responseBody = resp.body()) {
                    response = responseBody == null ? null : responseBody.string();
                }
            }
            if (response == null) {
                return Optional.empty();
            }
            String content = JsonParser.parseString(response)
                    .getAsJsonObject()
                    .getAsJsonArray("choices").get(0).getAsJsonObject()
                    .getAsJsonObject("message").get("content").getAsString();
            return content == null || content.isBlank() ? Optional.empty() : Optional.of(content);
        } catch (Exception e) {
            // 增强链路：失败静默降级，由上层回落模板
            return Optional.empty();
        }
    }

    /** 固定结构请求体的最小序列化（避免为五个字段引整套 Gson 反射）。 */
    private static String toJson(Map<String, Object> body) {
        String systemPrompt = (String) ((Map<?, ?>) ((List<?>) body.get("messages")).get(0)).get("content");
        String userPrompt = (String) ((Map<?, ?>) ((List<?>) body.get("messages")).get(1)).get("content");
        return "{\"model\":" + quote((String) body.get("model"))
                + ",\"messages\":[{\"role\":\"system\",\"content\":" + quote(systemPrompt)
                + "},{\"role\":\"user\",\"content\":" + quote(userPrompt)
                + "}],\"temperature\":0.3,\"max_tokens\":400,\"stream\":false}";
    }

    private static String quote(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
