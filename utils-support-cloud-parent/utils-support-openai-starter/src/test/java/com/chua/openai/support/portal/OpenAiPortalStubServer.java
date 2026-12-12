package com.chua.openai.support.portal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 门户测试的上游桩：只替换「真实网络端点」这一外部不可控依赖，
 * 产品逻辑（SDK 类型化调用、请求拼装、响应解析、门户映射）全部真实执行。
 *
 * <p>按路径分发固定响应并捕获请求路径/请求体/Authorization 头，供断言使用；
 * 未命中路径返回 404，绝不返回假成功。另支持按路径登记 SSE 事件流（每行一个
 * {@code data:} 事件、每帧后空行）与二进制响应体，前者供 Responses/流式测试，
 * 后者供音频门户的真实字节往返——桩只替换端点，不伪造业务成功。</p>
 */
final class OpenAiPortalStubServer implements AutoCloseable {

    /** 按路径登记的固定响应体（JSON）。 */
    private final Map<String, String> responses = new ConcurrentHashMap<>();
    /** 按路径登记的 SSE 事件流（每行一个 data 事件）。 */
    private final Map<String, List<String>> sseResponses = new ConcurrentHashMap<>();
    /** 按路径登记的二进制响应体。 */
    private final Map<String, byte[]> binaryResponses = new ConcurrentHashMap<>();
    /** 捕获到的请求路径（按序）。 */
    private final List<String> paths = new CopyOnWriteArrayList<>();
    /** 捕获到的请求体（按序，与 {@link #paths} 一一对应）。 */
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    /** 捕获到的 Authorization 头（按序）。 */
    private final List<String> auths = new CopyOnWriteArrayList<>();
    /** 捕获到的请求方法（按序）。 */
    private final List<String> methods = new CopyOnWriteArrayList<>();

    private HttpServer server;

    /**
     * 登记某路径的固定响应（JSON 文本）。
     *
     * @param path     请求路径（如 {@code /v1/chat/completions}）
     * @param jsonBody 响应体
     * @return 本桩实例（链式）
     */
    OpenAiPortalStubServer on(String path, String jsonBody) {
        responses.put(path, jsonBody);
        return this;
    }

    /**
     * 登记某路径的 SSE 事件流（每行一个 {@code data:} 事件，后随空行）。
     *
     * @param path   请求路径（如 {@code /v1/responses}）
     * @param events 事件 JSON 行（不含 {@code data:} 前缀）
     * @return 本桩实例（链式）
     */
    OpenAiPortalStubServer onSse(String path, String... events) {
        sseResponses.put(path, List.of(events));
        return this;
    }

    /**
     * 登记某路径的二进制响应体。
     *
     * @param path 请求路径（如 {@code /v1/audio/speech}）
     * @param body 响应字节
     * @return 本桩实例（链式）
     */
    OpenAiPortalStubServer onBinary(String path, byte[] body) {
        binaryResponses.put(path, body.clone());
        return this;
    }

    /**
     * 启动桩并返回 {@code http://127.0.0.1:<port>/v1} 形式的 baseUrl。
     *
     * @return 基础地址
     * @throws IOException 启动失败
     */
    String start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        paths.add(path);
        methods.add(exchange.getRequestMethod());
        auths.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        try (InputStream in = exchange.getRequestBody()) {
            bodies.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        List<String> sse = sseResponses.get(path);
        if (sse != null) {
            StringBuilder payload = new StringBuilder();
            for (String event : sse) {
                payload.append("data: ").append(event).append("\n\n");
            }
            byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            return;
        }
        byte[] binary = binaryResponses.get(path);
        if (binary != null) {
            exchange.sendResponseHeaders(200, binary.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(binary);
            }
            return;
        }
        String body = responses.get(path);
        if (body == null) {
            byte[] notFound = "{\"error\":{\"message\":\"no stub for path\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(404, notFound.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(notFound);
            }
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * @return 捕获到的请求路径（按序，不可变副本）
     */
    List<String> paths() {
        return List.copyOf(paths);
    }

    /**
     * @return 第一次命中请求的路径，无请求时返回空串
     */
    String firstPath() {
        return paths.isEmpty() ? "" : paths.get(0);
    }

    /**
     * @return 是否命中指定路径
     */
    boolean hit(String path) {
        return paths.contains(path);
    }

    /**
     * @return 合并后的全部请求体（便于断言关键字段）
     */
    String allBodies() {
        return String.join("\n", bodies);
    }

    /**
     * @return 第一次请求的 Authorization 头，无请求时返回空串
     */
    String firstAuth() {
        return auths.isEmpty() ? "" : auths.get(0);
    }

    /**
     * @return 到达桩的请求总数
     */
    int requestCount() {
        return paths.size();
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }
}
