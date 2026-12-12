package com.chua.common.support.ai.mcp;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * stdio 传输的 MCP 客户端：拉起外部 MCP 服务进程，按行收发 JSON-RPC。
 *
 * <p>与进程内实现的客户端（直接在 JVM 里提供工具）相对，本类连接的是独立进程的
 * MCP 服务端（例如 {@code fastsh mcp}、{@code npx <server>}）：通过
 * {@link ProcessBuilder} 启动子进程，在其标准输入上逐行写入 JSON-RPC 请求，
 * 在独立读取线程上逐行读取响应并按请求 {@code id} 多路复用回调用方。
 * 握手流程固定为 {@code initialize} → {@code notifications/initialized}，
 * 之后即可调用 {@code tools/list} 与 {@code tools/call}。</p>
 *
 * <h2>线程与生命周期</h2>
 * <ul>
 *   <li>写端以一把锁串行化，保证整行不被并发写交错；</li>
 *   <li>每个在途请求持有一个 {@link CompletableFuture}，按 id 关联响应，
 *       请求超时后从待响应表摘除，迟到的响应被丢弃而不是错配到后来者；</li>
 *   <li>子进程标准错误由守护线程排空并以 debug 级别记录，避免管道写满阻塞服务端；</li>
 *   <li>读线程遇 EOF（进程退出）时把全部在途请求失败收口，{@link #isInitialized()}
 *       随即回落为 false；再次调用时按需重新拉起进程（见 {@link #ensureInitialized()}）。</li>
 * </ul>
 *
 * <p>{@link #close()} 先关闭标准输入让服务端走 EOF 正常退出，等待短暂时间后
 * 依次升級为 {@code destroy()} 与 {@code destroyForcibly()}，重复调用安全。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public final class StdioMcpClient implements McpClient {

    /**
     * 缺省 initialize 握手超时（秒）。
     */
    private static final int DEFAULT_STARTUP_TIMEOUT_SECONDS = 30;

    /**
     * 缺省单请求超时（秒）。
     */
    private static final int DEFAULT_REQUEST_TIMEOUT_SECONDS = 60;

    /**
     * 关闭时等待进程优雅退出的时间（秒）。
     */
    private static final long CLOSE_GRACE_SECONDS = 2L;

    /**
     * {@code tools/list} 分页上限，防止服务端异常时无限翻页。
     */
    private static final int MAX_TOOL_PAGES = 100;

    /**
     * 服务进程启动命令（首元素为可执行文件，其余为参数）。
     */
    private final List<String> command;

    /**
     * 服务名，用于工具描述符与日志标记。
     */
    private final String serverName;

    /**
     * 追加到子进程环境变量的键值（在父进程环境基础上覆盖）。
     */
    private final Map<String, String> environment;

    /**
     * 子进程工作目录，为 {@code null} 表示继承当前进程目录。
     */
    private final Path workingDirectory;

    /**
     * {@code initialize} 握手超时。
     */
    private final Duration startupTimeout;

    /**
     * 单次 JSON-RPC 请求超时。
     */
    private final Duration requestTimeout;

    /**
     * 握手时上报的客户端名称。
     */
    private final String clientName;

    /**
     * 握手时上报的客户端版本。
     */
    private final String clientVersion;

    /**
     * 握手请求的协议版本。
     */
    private final String protocolVersion;

    /**
     * 请求 id 生成器（进程内单调递增）。
     */
    private final AtomicLong nextId = new AtomicLong(1L);

    /**
     * 在途请求表：id → 等待响应的 future。
     */
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();

    /**
     * 写端串行锁，保证一整行 JSON 不被并发写交错。
     */
    private final Object writeLock = new Object();

    /**
     * 初始化串行锁，保证并发首次调用只拉起一个进程。
     */
    private final Object initLock = new Object();

    /**
     * 当前子进程，{@code null} 表示尚未启动或已收尾。
     */
    private volatile Process process;

    /**
     * 子进程标准输入写入端。
     */
    private volatile BufferedWriter stdinWriter;

    /**
     * 握手完成标记；进程死亡时由读线程回落为 false。
     */
    private volatile boolean initialized;

    /**
     * 工具列表缓存，进程重启后失效重取。
     */
    private volatile List<McpToolDescriptor> cachedTools;

    /**
     * 构造指定命令的 stdio 客户端（其余参数取缺省值）。
     *
     * @param command 服务进程启动命令，至少包含可执行文件
     */
    private StdioMcpClient(Builder builder) {
        this.command = List.copyOf(builder.command);
        this.serverName = StringUtils.isBlank(builder.serverName)
                ? defaultServerName(builder.command) : builder.serverName.trim();
        this.environment = builder.environment == null
                ? Map.of() : Map.copyOf(builder.environment);
        this.workingDirectory = builder.workingDirectory;
        this.startupTimeout = builder.startupTimeout == null
                ? Duration.ofSeconds(DEFAULT_STARTUP_TIMEOUT_SECONDS) : builder.startupTimeout;
        this.requestTimeout = builder.requestTimeout == null
                ? Duration.ofSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS) : builder.requestTimeout;
        this.clientName = StringUtils.isBlank(builder.clientName)
                ? "chua-utils" : builder.clientName.trim();
        this.clientVersion = StringUtils.isBlank(builder.clientVersion)
                ? "1.0.0" : builder.clientVersion.trim();
        this.protocolVersion = StringUtils.isBlank(builder.protocolVersion)
                ? "2025-06-18" : builder.protocolVersion.trim();
    }

    /**
     * 创建构建器。
     *
     * @param command 服务进程启动命令（首元素为可执行文件）
     * @return 构建器
     */
    public static Builder builder(List<String> command) {
        return new Builder(command);
    }

    /**
     * 创建构建器。
     *
     * @param command 服务进程启动命令（首元素为可执行文件，其余为参数）
     * @return 构建器
     */
    public static Builder builder(String... command) {
        return new Builder(List.of(command));
    }

    /**
     * 按缺省参数直接创建命令客户端。
     *
     * @param command 服务进程启动命令（首元素为可执行文件，其余为参数）
     * @return 客户端实例
     */
    public static StdioMcpClient of(String... command) {
        return new StdioMcpClient(new Builder(List.of(command)));
    }

    /**
     * 服务进程启动命令（不可变副本）。
     *
     * @return 启动命令列表
     */
    public List<String> command() {
        return command;
    }

    /**
     * 服务名。
     *
     * @return 服务名
     */
    public String serverName() {
        return serverName;
    }

    /**
     * 握手并拉起子进程；重复调用安全（已初始化时直接返回）。
     *
     * <p>握手失败或进程拉起失败时抛 {@link IllegalStateException} 并把
     * {@link #isInitialized()} 保持为 false，不留下半启动的进程。</p>
     */
    @Override
    public void init() {
        if (isInitialized()) {
            return;
        }
        synchronized (initLock) {
            if (isInitialized()) {
                return;
            }
            startProcess();
            try {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("protocolVersion", protocolVersion);
                params.put("capabilities", Map.of());
                Map<String, Object> clientInfo = new LinkedHashMap<>();
                clientInfo.put("name", clientName);
                clientInfo.put("version", clientVersion);
                params.put("clientInfo", clientInfo);
                request("initialize", params, startupTimeout);
                notifyInitialized();
            } catch (RuntimeException failure) {
                shutdownProcess();
                throw new IllegalStateException(
                        "MCP 服务端握手失败: " + serverName + "（" + String.join(" ", command) + "）", failure);
            }
            initialized = true;
            cachedTools = null;
            log.debug("[mcp:{}] stdio 客户端已初始化: {}", serverName, String.join(" ", command));
        }
    }

    /**
     * 获取服务端工具列表（带分页跟随与进程内缓存）。
     *
     * <p>尚未初始化时先惰性初始化；初始化或调用失败时返回空列表并记录告警，
     * 不把单次拉取失败升级成调用方异常。</p>
     *
     * @return 工具描述符列表，无可用工具时为空列表
     */
    @Override
    public List<McpToolDescriptor> listTools() {
        List<McpToolDescriptor> cached = cachedTools;
        if (cached != null && isInitialized()) {
            return cached;
        }
        try {
            if (!ensureInitialized()) {
                return List.of();
            }
            List<McpToolDescriptor> tools = fetchTools();
            cachedTools = tools;
            return tools;
        } catch (RuntimeException failure) {
            log.warn("[mcp:{}] tools/list 失败: {}", serverName, failure.getMessage());
            return List.of();
        }
    }

    /**
     * 调用指定工具。
     *
     * <p>服务端返回 {@code isError=true} 的结果或 JSON-RPC 错误时，
     * 相应文本以 {@link McpToolResult#error(String)} 返回；超时、进程未拉起
     * 等传输层失败同样收口为错误结果，调用方无需再区分异常种类。</p>
     *
     * @param toolCall 工具调用请求（名称 + 参数）
     * @return 工具调用结果，成功时内容为文本（多段以换行连接）
     */
    @Override
    @SuppressWarnings("unchecked")
    public McpToolResult callTool(McpToolCall toolCall) {
        if (toolCall == null || StringUtils.isBlank(toolCall.getToolName())) {
            return McpToolResult.error("工具调用缺少工具名");
        }
        try {
            if (!ensureInitialized()) {
                return McpToolResult.error("MCP 服务端未初始化: " + serverName);
            }
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", toolCall.getToolName());
            Map<String, Object> arguments = toolCall.getArguments() == null
                    ? Map.of() : toolCall.getArguments();
            params.put("arguments", arguments);
            JsonNode result = request("tools/call", params, requestTimeout);
            return toToolResult(result);
        } catch (RuntimeException failure) {
            String message = failure.getMessage();
            return McpToolResult.error(StringUtils.isBlank(message)
                    ? "MCP 工具调用失败: " + toolCall.getToolName() : message);
        }
    }

    /**
     * 客户端是否已完成握手且子进程仍存活。
     *
     * @return 已初始化并存活时为 true
     */
    @Override
    public boolean isInitialized() {
        Process current = process;
        return initialized && current != null && current.isAlive();
    }

    /**
     * 关闭客户端：先关标准输入让服务端走 EOF 退出，再逐级终止进程；重复调用安全。
     */
    @Override
    public synchronized void close() {
        initialized = false;
        cachedTools = null;
        shutdownProcess();
    }

    /**
     * 惰性初始化：已初始化直接返回 true，否则尝试拉起并握手。
     *
     * @return 初始化成功且存活时为 true
     */
    private boolean ensureInitialized() {
        if (isInitialized()) {
            return true;
        }
        // 进程已死但标记未回落（读线程尚未观察到 EOF）时先收尾，避免残留句柄。
        Process stale = process;
        if (stale != null && !stale.isAlive()) {
            shutdownProcess();
        }
        try {
            init();
            return isInitialized();
        } catch (RuntimeException failure) {
            log.warn("[mcp:{}] 初始化失败: {}", serverName, failure.getMessage());
            return false;
        }
    }

    /**
     * 拉起子进程并启动标准输出读取与标准错误排空线程。
     *
     * @throws IllegalStateException 进程拉起失败
     */
    private void startProcess() {
        ProcessBuilder builder = new ProcessBuilder(command);
        if (workingDirectory != null) {
            builder.directory(workingDirectory.toFile());
        }
        if (!environment.isEmpty()) {
            builder.environment().putAll(environment);
        }
        builder.redirectErrorStream(false);
        Process started;
        try {
            started = builder.start();
        } catch (IOException failure) {
            throw new IllegalStateException(
                    "拉起 MCP 服务进程失败: " + String.join(" ", command), failure);
        }
        process = started;
        stdinWriter = new BufferedWriter(
                new OutputStreamWriter(started.getOutputStream(), StandardCharsets.UTF_8));
        Thread reader = new Thread(this::readLoop, "mcp-stdio-" + serverName + "-reader");
        reader.setDaemon(true);
        reader.start();
        Thread drainer = new Thread(() -> drainStderr(started), "mcp-stdio-" + serverName + "-stderr");
        drainer.setDaemon(true);
        drainer.start();
    }

    /**
     * 逐行读取服务端输出，按 id 分发到在途请求；通知（无 id）只记日志。
     *
     * <p>EOF 意味着进程退出：全部在途请求以异常收口并回落初始化标记。
     * 单行解析失败只告警跳过，不打断读取循环。</p>
     */
    private void readLoop() {
        Process current = process;
        if (current == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                dispatch(line);
            }
        } catch (IOException failure) {
            log.debug("[mcp:{}] 标准输出读取中断: {}", serverName, failure.getMessage());
        } finally {
            failPending(new IllegalStateException("MCP 服务进程已退出: " + serverName));
            if (process == current) {
                initialized = false;
                cachedTools = null;
            }
        }
    }

    /**
     * 排空子进程标准错误，避免其管道写满反压服务端；内容只以 debug 级别记录。
     *
     * @param target 子进程
     */
    private void drainStderr(Process target) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(target.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    log.debug("[mcp:{}] {}", serverName, line);
                }
            }
        } catch (IOException ignored) {
            // 进程退出时排空线程随管道关闭结束，没有可恢复动作。
        }
    }

    /**
     * 将一行服务端输出分发到对应在途请求。
     *
     * @param line 一行 JSON
     */
    private void dispatch(String line) {
        JsonNode node;
        try {
            node = Json.parse(line);
        } catch (RuntimeException failure) {
            log.warn("[mcp:{}] 忽略无法解析的服务端输出: {}", serverName, abbreviate(line));
            return;
        }
        JsonNode idNode = node.get("id");
        if (idNode.isMissingValue() || idNode.isNull()) {
            // 服务端主动通知：当前契约只消费请求-响应，通知到此为止。
            String method = node.get("method").toStringValue();
            if (StringUtils.isNotBlank(method)) {
                log.debug("[mcp:{}] 收到服务端通知（忽略）: {}", serverName, method);
            }
            return;
        }
        long id = idNode.toLongValue(Long.MIN_VALUE);
        CompletableFuture<JsonNode> waiter = pending.remove(id);
        if (waiter == null) {
            // 请求已超时被摘除，迟到响应直接丢弃。
            log.debug("[mcp:{}] 忽略迟到响应 id={}", serverName, id);
            return;
        }
        JsonNode error = node.get("error");
        if (!error.isMissingValue() && !error.isNull()) {
            String message = error.get("message").toStringValue("MCP 服务端返回错误");
            waiter.completeExceptionally(new McpRequestException(message));
            return;
        }
        JsonNode result = node.get("result");
        waiter.complete(result.isMissingValue() ? JsonNode.valueOf(Map.of()) : result);
    }

    /**
     * 发送一次带响应等待的请求。
     *
     * @param method         JSON-RPC 方法名
     * @param params         请求参数对象
     * @param timeout        等待响应超时
     * @return {@code result} 节点
     * @throws McpRequestException 写入失败、响应为错误、超时或等待被中断
     */
    private JsonNode request(String method, Map<String, Object> params, Duration timeout) {
        long id = nextId.getAndIncrement();
        CompletableFuture<JsonNode> waiter = new CompletableFuture<>();
        pending.put(id, waiter);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("jsonrpc", "2.0");
        envelope.put("id", id);
        envelope.put("method", method);
        envelope.put("params", params);
        try {
            writeLine(Json.toJson(envelope));
        } catch (RuntimeException failure) {
            pending.remove(id);
            throw failure;
        }
        try {
            return waiter.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            pending.remove(id);
            throw new McpRequestException("MCP 请求超时（" + timeout.toMillis() + "ms）: " + method);
        } catch (InterruptedException failure) {
            pending.remove(id);
            Thread.currentThread().interrupt();
            throw new McpRequestException("MCP 请求被中断: " + method);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof McpRequestException requestFailure) {
                throw requestFailure;
            }
            throw new McpRequestException(cause == null || cause.getMessage() == null
                    ? "MCP 请求失败: " + method : cause.getMessage());
        }
    }

    /**
     * 发送一条无响应的通知（如 {@code notifications/initialized}）。
     *
     * @param method 通知方法名
     */
    private void notifyInitialized() {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("jsonrpc", "2.0");
        envelope.put("method", "notifications/initialized");
        try {
            writeLine(Json.toJson(envelope));
        } catch (RuntimeException failure) {
            throw new McpRequestException("发送 notifications/initialized 失败", failure);
        }
    }

    /**
     * 写出一行 JSON 并立即刷出（服务端按行驱动，必须及进可达）。
     *
     * @param line JSON 文本（不含换行）
     * @throws McpRequestException 写入端不可用或写入失败
     */
    private void writeLine(String line) {
        BufferedWriter writer = stdinWriter;
        Process current = process;
        if (writer == null || current == null || !current.isAlive()) {
            throw new McpRequestException("MCP 服务进程不可用: " + serverName);
        }
        synchronized (writeLock) {
            try {
                writer.write(line);
                writer.newLine();
                writer.flush();
            } catch (IOException failure) {
                throw new McpRequestException("写入 MCP 服务进程失败: " + failure.getMessage(), failure);
            }
        }
    }

    /**
     * 跟随分页拉取全部工具（{@code nextCursor} 不为空时继续翻页）。
     *
     * @return 工具描述符列表
     */
    @SuppressWarnings("unchecked")
    private List<McpToolDescriptor> fetchTools() {
        List<McpToolDescriptor> tools = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < MAX_TOOL_PAGES; page++) {
            Map<String, Object> params = new LinkedHashMap<>();
            if (StringUtils.isNotBlank(cursor)) {
                params.put("cursor", cursor);
            }
            JsonNode result = request("tools/list", params, requestTimeout);
            JsonNode items = result.get("tools");
            if (items.isArray()) {
                for (int index = 0; index < items.size(); index++) {
                    JsonNode item = items.get(index);
                    String name = item.get("name").toStringValue();
                    if (StringUtils.isBlank(name)) {
                        continue;
                    }
                    String description = item.get("description").toStringValue("");
                    Object schemaValue = item.get("inputSchema").getValue();
                    Map<String, Object> schema = schemaValue instanceof Map<?, ?> map
                            ? toStringKeyMap(map) : Map.of("type", "object", "properties", Map.of());
                    tools.add(new McpToolDescriptor(name, serverName, description, schema));
                }
            }
            cursor = result.get("nextCursor").toStringValue();
            if (StringUtils.isBlank(cursor)) {
                break;
            }
        }
        return List.copyOf(tools);
    }

    /**
     * 把 {@code tools/call} 结果节点转成 {@link McpToolResult}。
     *
     * <p>文本内容取 {@code content[].text} 并以换行连接；非文本内容项
     * 序列化为 JSON 字符串保留原文；{@code isError=true} 时收口为错误结果。</p>
     *
     * @param result {@code tools/call} 的 {@code result} 节点
     * @return 工具结果
     */
    private McpToolResult toToolResult(JsonNode result) {
        JsonNode content = result.get("content");
        StringBuilder text = new StringBuilder();
        if (content.isArray()) {
            for (int index = 0; index < content.size(); index++) {
                JsonNode block = content.get(index);
                String blockText = block.get("text").toStringValue();
                if (blockText != null) {
                    if (text.length() > 0) {
                        text.append('\n');
                    }
                    text.append(blockText);
                } else if (!block.isMissingValue()) {
                    Object value = block.getValue();
                    if (value != null) {
                        if (text.length() > 0) {
                            text.append('\n');
                        }
                        text.append(Json.toJson(value));
                    }
                }
            }
        }
        // 少数服务端把结构化结果放在 structuredContent 且无 content 文本，此时保留其 JSON。
        if (text.length() == 0) {
            JsonNode structured = result.get("structuredContent");
            if (!structured.isMissingValue() && !structured.isNull()) {
                text.append(Json.toJson(structured.getValue()));
            }
        }
        if (result.get("isError").toBooleanValue(false)) {
            return McpToolResult.error(text.length() == 0 ? "工具执行失败" : text.toString());
        }
        return McpToolResult.success(text.toString());
    }

    /**
     * 失败收口当前全部在途请求。
     *
     * @param failure 失败原因
     */
    private void failPending(Throwable failure) {
        for (Map.Entry<Long, CompletableFuture<JsonNode>> entry : pending.entrySet()) {
            if (pending.remove(entry.getKey(), entry.getValue())) {
                entry.getValue().completeExceptionally(failure);
            }
        }
    }

    /**
     * 收尾子进程：关标准输入 → 等待 → {@code destroy} → {@code destroyForcibly}。
     *
     * <p>在途请求由读线程 EOF 分支收口；若进程已无法读出 EOF（如被外部强杀后
     * 管道残留），这里再兜底失败收口一次，保证调用方不悬挂。</p>
     */
    private void shutdownProcess() {
        Process current = process;
        BufferedWriter writer = stdinWriter;
        process = null;
        stdinWriter = null;
        initialized = false;
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 关闭失败不影响后续终止流程。
            }
        }
        if (current != null) {
            boolean exited = awaitExit(current, CLOSE_GRACE_SECONDS);
            if (!exited && current.isAlive()) {
                current.destroy();
                exited = awaitExit(current, CLOSE_GRACE_SECONDS);
            }
            if (!exited && current.isAlive()) {
                current.destroyForcibly();
            }
        }
        failPending(new IllegalStateException("MCP 客户端已关闭: " + serverName));
    }

    /**
     * 等待进程在限时内退出。
     *
     * @param target  子进程
     * @param seconds 等待秒数
     * @return 已退出时为 true
     */
    private static boolean awaitExit(Process target, long seconds) {
        try {
            return target.waitFor(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return !target.isAlive();
        }
    }

    /**
     * 由启动命令推导服务名（可执行文件基名，去扩展名）。
     *
     * @param command 启动命令
     * @return 服务名
     */
    private static String defaultServerName(List<String> command) {
        if (command == null || command.isEmpty()) {
            return "stdio";
        }
        String executable = command.get(0);
        int slash = Math.max(executable.lastIndexOf('/'), executable.lastIndexOf('\\'));
        String base = slash >= 0 ? executable.substring(slash + 1) : executable;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        return StringUtils.isBlank(base) ? "stdio" : base;
    }

    /**
     * 把任意键的对象转成字符串键的有序映射（值保持原样）。
     *
     * @param map 原始映射
     * @return 字符串键映射
     */
    private static Map<String, Object> toStringKeyMap(Map<?, ?> map) {
        Map<String, Object> converted = new LinkedHashMap<>(map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            converted.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return converted;
    }

    /**
     * 截断长行，避免告警日志被异常输出淹没。
     *
     * @param text 原文本
     * @return 不超过 200 字符的文本
     */
    private static String abbreviate(String text) {
        return text == null || text.length() <= 200 ? text : text.substring(0, 200);
    }

    /**
     * 构建参数。
     *
     * @author CH
     * @since 4.0.0.52
     */
    public static final class Builder {

        /**
         * 服务进程启动命令。
         */
        private List<String> command;

        /**
         * 服务名，缺省由命令首元素推导。
         */
        private String serverName;

        /**
         * 追加到子进程环境变量的键值。
         */
        private Map<String, String> environment;

        /**
         * 子进程工作目录。
         */
        private Path workingDirectory;

        /**
         * {@code initialize} 握手超时。
         */
        private Duration startupTimeout;

        /**
         * 单次请求超时。
         */
        private Duration requestTimeout;

        /**
         * 握手上报的客户端名称。
         */
        private String clientName;

        /**
         * 握手上报的客户端版本。
         */
        private String clientVersion;

        /**
         * 握手请求的协议版本。
         */
        private String protocolVersion;

        /**
         * 创建构建器。
         *
         * @param command 服务进程启动命令，至少包含可执行文件
         */
        public Builder(List<String> command) {
            if (command == null || command.isEmpty()) {
                throw new IllegalArgumentException("MCP 服务进程命令不能为空");
            }
            this.command = new ArrayList<>(command);
        }

        /**
         * 覆盖服务进程启动命令。
         *
         * @param command 服务进程启动命令，至少包含可执行文件
         * @return 本构建器
         */
        public Builder command(List<String> command) {
            if (command == null || command.isEmpty()) {
                throw new IllegalArgumentException("MCP 服务进程命令不能为空");
            }
            this.command = new ArrayList<>(command);
            return this;
        }

        /**
         * 覆盖服务进程启动命令。
         *
         * @param command 服务进程启动命令，至少包含可执行文件
         * @return 本构建器
         */
        public Builder command(String... command) {
            return command(List.of(command));
        }

        /**
         * 设置服务名（工具描述符与日志标记）。
         *
         * @param serverName 服务名，空时按命令推导
         * @return 本构建器
         */
        public Builder serverName(String serverName) {
            this.serverName = serverName;
            return this;
        }

        /**
         * 设置要追加到子进程环境变量的键值（在父进程环境上覆盖）。
         *
         * @param environment 环境变量键值，{@code null} 表示不追加
         * @return 本构建器
         */
        public Builder environment(Map<String, String> environment) {
            this.environment = environment;
            return this;
        }

        /**
         * 设置子进程工作目录。
         *
         * @param workingDirectory 工作目录，{@code null} 表示继承当前进程目录
         * @return 本构建器
         */
        public Builder workingDirectory(Path workingDirectory) {
            this.workingDirectory = workingDirectory;
            return this;
        }

        /**
         * 设置 {@code initialize} 握手超时。
         *
         * @param startupTimeout 握手超时，{@code null} 表示取缺省值
         * @return 本构建器
         */
        public Builder startupTimeout(Duration startupTimeout) {
            this.startupTimeout = startupTimeout;
            return this;
        }

        /**
         * 设置单次请求超时。
         *
         * @param requestTimeout 单请求超时，{@code null} 表示取缺省值
         * @return 本构建器
         */
        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        /**
         * 设置握手上报的客户端名称。
         *
         * @param clientName 客户端名称
         * @return 本构建器
         */
        public Builder clientName(String clientName) {
            this.clientName = clientName;
            return this;
        }

        /**
         * 设置握手上报的客户端版本。
         *
         * @param clientVersion 客户端版本
         * @return 本构建器
         */
        public Builder clientVersion(String clientVersion) {
            this.clientVersion = clientVersion;
            return this;
        }

        /**
         * 设置握手请求的协议版本。
         *
         * @param protocolVersion 协议版本（如 {@code 2025-06-18}）
         * @return 本构建器
         */
        public Builder protocolVersion(String protocolVersion) {
            this.protocolVersion = protocolVersion;
            return this;
        }

        /**
         * 构建客户端。
         *
         * @return 客户端实例
         */
        public StdioMcpClient build() {
            return new StdioMcpClient(this);
        }
    }

    /**
     * 协议层请求失败（服务端错误响应、超时、写入失败等）。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class McpRequestException extends RuntimeException {

        /**
         * 创建异常。
         *
         * @param message 失败说明
         */
        private McpRequestException(String message) {
            super(message);
        }

        /**
         * 创建异常。
         *
         * @param message 失败说明
         * @param cause   根因
         */
        private McpRequestException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
