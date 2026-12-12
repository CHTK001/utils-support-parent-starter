package com.chua.opentelemetry.support;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本地 HTTP 桩（测试基础设施，不是被测产品）。
 * <p>
 * 用真实 {@link HttpServer} 回放 OTLP 响应，让导出链路走真实 socket，
 * 不 mock 产品逻辑。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class LocalHttpStub implements AutoCloseable {

    /**
     * 固定响应
     *
     * @param status 状态码
     * @param body   响应体
     */
    private record Response(int status, String body) {
    }

    private final HttpServer server;
    private final Map<String, Response> responses = new ConcurrentHashMap<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<Headers> lastHeaders = new AtomicReference<>();
    private final AtomicReference<byte[]> lastBody = new AtomicReference<>(new byte[0]);

    public LocalHttpStub() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    /**
     * 注册某路径的响应
     *
     * @param path   请求路径
     * @param status 状态码
     * @param body   响应体
     * @return this
     */
    public LocalHttpStub respond(String path, int status, String body) {
        responses.put(path, new Response(status, body));
        return this;
    }

    /**
     * 处理请求并记录最后一次请求
     *
     * @param exchange 交换对象
     * @throws IOException 写响应失败
     */
    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        lastPath.set(exchange.getRequestURI().getPath());
        lastQuery.set(exchange.getRequestURI().getRawQuery());
        lastHeaders.set(exchange.getRequestHeaders());
        lastBody.set(exchange.getRequestBody().readAllBytes());
        Response response = responses.getOrDefault(exchange.getRequestURI().getPath(),
                new Response(404, "not found"));
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String base() {
        return "http://127.0.0.1:" + port();
    }

    public int requests() {
        return requests.get();
    }

    public String lastPath() {
        return lastPath.get();
    }

    public String lastQuery() {
        return lastQuery.get();
    }

    public String header(String name) {
        Headers headers = lastHeaders.get();
        return headers == null ? null : headers.getFirst(name);
    }

    public String lastBodyString() {
        return new String(lastBody.get(), StandardCharsets.UTF_8);
    }

    public byte[] lastBodyBytes() {
        return lastBody.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
