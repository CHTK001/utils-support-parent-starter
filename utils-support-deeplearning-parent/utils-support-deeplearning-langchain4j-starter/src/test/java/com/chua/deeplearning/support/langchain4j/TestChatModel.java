package com.chua.deeplearning.support.langchain4j;

import com.chua.common.support.lang.json.Json;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 测试专用最小 ChatModel：把消息转发到 OpenAI 兼容 {@code /chat/completions}。
 *
 * <p>只做文本对话（不转发工具定义），供主从编排用例真实打上游；不进生产代码。</p>
 *
 * @author CH
 */
final class TestChatModel implements ChatModel {

    /** HTTP 客户端。 */
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    /** 端点（形如 https://api.agnes-ai.cn/v1）。 */
    private final String baseUrl;

    /** 模型名。 */
    private final String model;

    /** 凭据。 */
    private final String key;

    /**
     * 构造。
     *
     * @param baseUrl 端点
     * @param model   模型
     * @param key     凭据
     */
    TestChatModel(String baseUrl, String model, String key) {
        this.baseUrl = baseUrl;
        this.model = model;
        this.key = key;
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        List<Map<String, Object>> messages = new ArrayList<>();
        for (ChatMessage message : request.messages()) {
            if (message instanceof SystemMessage system) {
                messages.add(Map.of("role", "system", "content", system.text()));
            } else if (message instanceof UserMessage user) {
                messages.add(Map.of("role", "user", "content", user.singleText()));
            } else if (message instanceof AiMessage ai) {
                messages.add(Map.of("role", "assistant", "content", ai.text() == null ? "" : ai.text()));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        String json;
        try {
            json = Json.toJson(body);
        } catch (RuntimeException failure) {
            return ChatResponse.builder().aiMessage(AiMessage.from("")).build();
        }
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(base + "/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        try {
            HttpResponse<String> response = http.send(httpRequest,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("upstream HTTP " + response.statusCode()
                        + ": " + abbreviate(response.body()));
            }
            Map<String, Object> parsed = Json.fromJson(response.body());
            Object choices = parsed == null ? null : parsed.get("choices");
            if (choices instanceof List<?> list && !list.isEmpty()
                    && list.get(0) instanceof Map<?, ?> choice
                    && choice.get("message") instanceof Map<?, ?> message) {
                Object content = message.get("content");
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from(content == null ? "" : String.valueOf(content)))
                        .build();
            }
            return ChatResponse.builder().aiMessage(AiMessage.from("")).build();
        } catch (IOException failure) {
            throw new IllegalStateException("upstream request failed: " + failure, failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("upstream request interrupted", interrupted);
        }
    }

    /**
     * 截断响应正文。
     *
     * @param value 正文
     * @return 截断后的正文
     */
    private static String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 300 ? value : value.substring(0, 300) + "...";
    }
}
