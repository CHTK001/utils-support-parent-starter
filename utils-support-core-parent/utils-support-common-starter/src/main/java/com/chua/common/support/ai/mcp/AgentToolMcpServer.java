package com.chua.common.support.ai.mcp;

import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.StringUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 进程内 MCP 服务端：把本进程注册的 {@link AgentTool} 以 MCP 工具形式暴露给子进程运行时。
 *
 * <p>opencode / Codex CLI / Claude Code 都是独立进程，无法回调本进程的 Java 对象，
 * 因此 {@link AgentTool} 无法像 langchain4j / agentscope 那样直接注册进工具循环。
 * 本类在宿主 JVM 内起一个仅监听回环地址的 MCP 服务端（streamable HTTP 传输），
 * 由子进程按 MCP 协议连接后调用工具；执行仍在宿主 JVM 内完成，凭据不落到子进程。</p>
 *
 * <h2>协议边界</h2>
 * <ul>
 *   <li>只实现 MCP 的工具子集：{@code initialize}、{@code notifications/initialized}、
 *       {@code ping}、{@code tools/list}、{@code tools/call}。资源、提示词、采样一律不声明，
 *       客户端不会尝试使用未声明的能力。</li>
 *   <li>POST 一律以 {@code application/json} 单条 JSON-RPC 响应（MCP 允许的两种形态之一），
 *       不建立服务端推送流；GET 明确回 405 并给出 {@code Allow}，符合规范对
 *       「不提供服务端流」的约定。</li>
 *   <li>{@code tools/call} 的业务异常按 MCP 语义返回 {@code isError=true} 的结果而不是
 *       JSON-RPC 错误——模型需要看到失败原因并改道，协议层错误只用于报文本身非法。</li>
 *   <li>鉴权为一次性随机令牌，校验 {@code Authorization: Bearer}；令牌随实例生成，
 *       不写日志、不落盘。</li>
 * </ul>
 *
 * <p>默认线程模型为每个请求一个虚拟线程，HTTP 服务只绑回环地址。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class AgentToolMcpServer implements AutoCloseable {

    /** MCP 服务端名称，出现在 {@code initialize} 的 {@code serverInfo} 中。 */
    private static final String SERVER_VERSION = "1.0.0";

    /** 未提供协议版本时的回退值（当前 MCP 规范版本）。 */
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";

    /** 请求体上限，避免无界读取。 */
    private static final int MAX_REQUEST_BYTES = 1024 * 1024;

    /** 服务名（不含空白），供日志与 serverInfo 使用。 */
    private final String name;

    /** 以工具名为键的有序工具表。 */
    private final Map<String, AgentTool> tools;

    /** 一次性访问令牌。 */
    private final String token;

    /** 服务端实例，{@code null} 表示尚未启动。 */
    private volatile HttpServer server;

    /** 请求执行器。 */
    private volatile ExecutorService executor;

    /** 会话标识，按实例固定，回显给客户端。 */
    private final String sessionId;

    /** 入口路径。 */
    private final String path;

    /**
     * 创建尚未启动的服务端。
     *
     * @param name  服务名，用于 MCP {@code serverInfo}
     * @param tools 要暴露的工具；不能为空
     */
    public AgentToolMcpServer(String name, Collection<AgentTool> tools) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("MCP 服务名不能为空");
        }
        if (tools == null || tools.isEmpty()) {
            throw new IllegalArgumentException("MCP 服务至少需要一个工具");
        }
        Map<String, AgentTool> ordered = new LinkedHashMap<>();
        for (AgentTool tool : tools) {
            if (tool == null) {
                throw new IllegalArgumentException("MCP 工具不能为 null");
            }
            if (ordered.put(tool.getName(), tool) != null) {
                throw new IllegalArgumentException("MCP 工具名重复: " + tool.getName());
            }
        }
        this.name = name.trim();
        this.tools = ordered;
        this.token = randomHex(24);
        this.sessionId = randomHex(16);
        this.path = "/" + this.name.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    /**
     * 启动服务端；重复调用返回同一地址。
     *
     * @return 客户端应连接的 MCP 端点（含路径）
     * @throws IllegalStateException 端口绑定失败
     */
    public synchronized String start() {
        HttpServer current = server;
        if (current != null) {
            return endpoint();
        }
        try {
            HttpServer created = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            created.createContext(path, this::handle);
            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            created.setExecutor(pool);
            created.start();
            executor = pool;
            server = created;
            return endpoint();
        } catch (IOException e) {
            throw new IllegalStateException("启动 " + name + " MCP 服务端失败", e);
        }
    }

    /**
     * 客户端连接地址。
     *
     * @return 已启动时为 {@code http://127.0.0.1:<port>/<name>}，未启动为 {@code null}
     */
    public String endpoint() {
        HttpServer current = server;
        return current == null ? null : "http://127.0.0.1:" + current.getAddress().getPort() + path;
    }

    /**
     * 服务端已监听时为 true。
     *
     * @return 是否已启动
     */
    public boolean isRunning() {
        return server != null;
    }

    /**
     * 访问令牌；用于 {@code Authorization: Bearer} 头。
     *
     * @return 一次性随机令牌
     */
    public String token() {
        return token;
    }

    /**
     * 服务名。
     *
     * @return 服务名
     */
    public String name() {
        return name;
    }

    /**
     * 暴露的工具名（按注册顺序）。
     *
     * @return 不可变工具名列表
     */
    public List<String> toolNames() {
        return List.copyOf(tools.keySet());
    }

    /**
     * 停止服务端并释放端口；重复调用安全。
     */
    @Override
    public synchronized void close() {
        HttpServer current = server;
        server = null;
        ExecutorService pool = executor;
        executor = null;
        if (current != null) {
            current.stop(0);
        }
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /**
     * 处理一次 HTTP 请求。
     *
     * @param exchange 请求
     */
    private void handle(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            if ("POST".equalsIgnoreCase(method)) {
                post(exchange);
            } else if ("DELETE".equalsIgnoreCase(method)) {
                // 无会话状态，终止会话即为空操作。
                exchange.getResponseHeaders().set("Allow", "POST, DELETE");
                write(exchange, 200, null, null);
            } else {
                exchange.getResponseHeaders().set("Allow", "POST, DELETE");
                write(exchange, 405, error(null, -32600, "该 MCP 服务端不提供服务端推送流"), null);
            }
        } catch (IOException ignored) {
            // 客户端提前断开：没有可恢复动作，也不再写响应。
        } catch (RuntimeException failure) {
            try {
                write(exchange, 500, error(null, -32603, "MCP 服务端内部错误"), null);
            } catch (IOException ignored) {
                // 已无法回写。
            }
        } finally {
            exchange.close();
        }
    }

    /**
     * 处理 JSON-RPC 请求。
     *
     * @param exchange 请求
     * @throws IOException 读写失败
     */
    private void post(HttpExchange exchange) throws IOException {
        if (!authorized(exchange)) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            write(exchange, 401, error(null, -32001, "MCP 访问令牌无效"), null);
            return;
        }
        String body = read(exchange.getRequestBody());
        JsonNode request;
        try {
            request = Json.parse(body);
        } catch (RuntimeException failure) {
            write(exchange, 400, error(null, -32700, "请求不是合法 JSON"), null);
            return;
        }
        if (!request.isObject()) {
            write(exchange, 400, error(null, -32600, "请求必须是 JSON-RPC 对象"), null);
            return;
        }
        JsonNode idNode = request.get("id");
        Object id = idNode.isMissingValue() || idNode.isNull() ? null : idNode.getValue();
        JsonNode methodNode = request.get("method");
        String method = methodNode.toStringValue();
        if (StringUtils.isBlank(method)) {
            write(exchange, 400, error(id, -32600, "缺少 method"), null);
            return;
        }
        Map<String, Object> response;
        String session = null;
        switch (method) {
            case "initialize" -> {
                response = result(id, initialize(request.get("params")));
                session = sessionId;
            }
            case "ping" -> response = result(id, Map.of());
            case "tools/list" -> response = result(id, Map.of("tools", toolList()));
            case "tools/call" -> response = result(id, callTool(request.get("params")));
            default -> {
                if (method.startsWith("notifications/")) {
                    // 通知没有响应体，按规范回 202。
                    write(exchange, 202, null, null);
                    return;
                }
                response = error(id, -32601, "未实现的方法: " + method);
            }
        }
        exchange.getResponseHeaders().set("MCP-Protocol-Version", protocolVersion(request.get("params")));
        write(exchange, 200, response, session);
    }

    /**
     * 生成 {@code initialize} 结果。
     *
     * @param params 请求参数
     * @return 结果对象
     */
    private Map<String, Object> initialize(JsonNode params) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", protocolVersion(params));
        Map<String, Object> capabilities = new LinkedHashMap<>();
        Map<String, Object> toolsCapability = new LinkedHashMap<>();
        toolsCapability.put("listChanged", false);
        capabilities.put("tools", toolsCapability);
        result.put("capabilities", capabilities);
        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", name);
        serverInfo.put("version", SERVER_VERSION);
        result.put("serverInfo", serverInfo);
        return result;
    }

    /**
     * 回显客户端请求的协议版本，缺省时用当前规范版本。
     *
     * @param params 请求参数
     * @return 协议版本
     */
    private static String protocolVersion(JsonNode params) {
        String requested = params.get("protocolVersion").toStringValue();
        return StringUtils.isBlank(requested) ? DEFAULT_PROTOCOL_VERSION : requested.trim();
    }

    /**
     * 构造 {@code tools/list} 的工具清单。
     *
     * @return MCP 工具定义列表
     */
    private List<Map<String, Object>> toolList() {
        List<Map<String, Object>> list = new ArrayList<>(tools.size());
        for (AgentTool tool : tools.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", tool.getName());
            if (StringUtils.isNotBlank(tool.getDescription())) {
                item.put("description", tool.getDescription());
            }
            item.put("inputSchema", tool.getParameters() == null
                    ? Map.of("type", "object", "properties", Map.of()) : tool.getParameters());
            list.add(item);
        }
        return list;
    }

    /**
     * 执行一次工具调用，业务失败转 {@code isError} 结果。
     *
     * @param params 请求参数（{@code name} / {@code arguments}）
     * @return 工具调用结果
     */
    private Map<String, Object> callTool(JsonNode params) {
        String toolName = params.get("name").toStringValue();
        AgentTool tool = toolName == null ? null : tools.get(toolName.trim());
        if (tool == null) {
            return toolError("未知工具: " + toolName);
        }
        JsonNode argumentsNode = params.get("arguments");
        Map<String, Object> arguments = new LinkedHashMap<>();
        if (argumentsNode.isObject()) {
            Object raw = argumentsNode.getValue();
            if (raw instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    arguments.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        }
        try {
            Object value = tool.getExecutor().execute(arguments);
            return toolText(value == null ? "" : String.valueOf(value));
        } catch (RuntimeException failure) {
            String message = failure.getMessage();
            return toolError(StringUtils.isBlank(message) ? failure.getClass().getSimpleName() : message);
        }
    }

    /**
     * 成功结果。
     *
     * @param text 文本内容
     * @return MCP 结果
     */
    private static Map<String, Object> toolText(String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", text);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(content));
        result.put("isError", false);
        return result;
    }

    /**
     * 失败结果（模型可见的失败原因，不升级为协议错误）。
     *
     * @param message 失败原因
     * @return MCP 结果
     */
    private static Map<String, Object> toolError(String message) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", message == null ? "工具执行失败" : message);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(content));
        result.put("isError", true);
        return result;
    }

    /**
     * 校验访问令牌。
     *
     * @param exchange 请求
     * @return 令牌正确时为 true
     */
    private boolean authorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (StringUtils.isBlank(header)) {
            return false;
        }
        String value = header.trim();
        if (!value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        return constantTimeEquals(token, value.substring(7).trim());
    }

    /**
     * 常数时间比较，避免令牌被逐字节试探。
     *
     * @param expected 期望值
     * @param actual   实际值
     * @return 完全一致时为 true
     */
    private static boolean constantTimeEquals(String expected, String actual) {
        byte[] left = expected.getBytes(StandardCharsets.UTF_8);
        byte[] right = actual.getBytes(StandardCharsets.UTF_8);
        if (left.length != right.length) {
            return false;
        }
        int diff = 0;
        for (int index = 0; index < left.length; index++) {
            diff |= left[index] ^ right[index];
        }
        return diff == 0;
    }

    /**
     * 构造 JSON-RPC 成功响应。
     *
     * @param id    请求标识
     * @param value 结果
     * @return 响应对象
     */
    private static Map<String, Object> result(Object id, Object value) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", value);
        return response;
    }

    /**
     * 构造 JSON-RPC 错误响应。
     *
     * @param id      请求标识
     * @param code    错误码
     * @param message 错误说明
     * @return 响应对象
     */
    private static Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("code", code);
        detail.put("message", message);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", detail);
        return response;
    }

    /**
     * 读取请求体。
     *
     * @param stream 请求体
     * @return 文本
     * @throws IOException 读取失败或超限
     */
    private static String read(InputStream stream) throws IOException {
        byte[] buffer = stream.readNBytes(MAX_REQUEST_BYTES + 1);
        if (buffer.length > MAX_REQUEST_BYTES) {
            throw new IOException("MCP 请求体超过上限");
        }
        return new String(buffer, StandardCharsets.UTF_8);
    }

    /**
     * 写出响应。
     *
     * @param exchange 请求
     * @param status   HTTP 状态码
     * @param body     JSON 响应体，{@code null} 表示空响应
     * @param session  会话标识，非空时回显
     * @throws IOException 写出失败
     */
    private static void write(HttpExchange exchange, int status, Object body, String session) throws IOException {
        if (session != null) {
            exchange.getResponseHeaders().set("Mcp-Session-Id", session);
        }
        if (body == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] payload = Json.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(payload);
        }
    }

    /**
     * 生成随机十六进制串。
     *
     * @param bytes 随机字节数
     * @return 小写十六进制串
     */
    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        new SecureRandom().nextBytes(buffer);
        StringBuilder builder = new StringBuilder(bytes * 2);
        for (byte value : buffer) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }
}
