package com.chua.asynctask.dispatch;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.taskdistribution.manager.TaskManager;
import com.chua.common.support.taskdistribution.node.NodeMeta;
import com.chua.common.support.taskdistribution.node.NodeTable;
import com.chua.common.support.taskdistribution.task.Task;
import com.chua.common.support.taskdistribution.task.TaskStatus;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 远端派发客户端：经 HTTP 把任务提交到工作端节点。
 *
 * <p>节点由 {@link NodeTable} 提供（按 {@code targetNodeId} 精确选择，或按标签 +
 * 策略选择）；没有可用节点时直接抛 {@link IllegalStateException}，不静默改走本机。</p>
 *
 * <p>协议：{@code POST /v2/taskdistribution/task/submit} 返回
 * {@code {"taskId":"...","status":"PENDING"}}；{@code GET /v2/taskdistribution/task/{taskId}}
 * 返回 {@code {"status":"SUCCESS","result":{"success":true,"data":"...","errorMessage":null,...}}}。
 * 服务端配置了令牌时，请求必须带 {@code X-Task-Token}。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class HttpTaskDispatchClient implements TaskDispatchClient {

    /**
     * 提交端点
     */
    private static final String SUBMIT_PATH = "/v2/taskdistribution/task/submit";
    /**
     * 详情端点前缀
     */
    private static final String TASK_PATH = "/v2/taskdistribution/task/";

    /**
     * 集群内机器调用使用的 User-Agent。
     *
     * <p>宿主的爬虫 UA 嗅探会把 JDK 默认的 {@code Java-http-client/x} 判为机器人并回 403，
     * 因此派发客户端必须显式带一个稳定的非机器人 UA。</p>
     */
    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (compatible; chua-task-dispatch/1.0; +https://chua.starter)";

    /**
     * 节点注册表
     */
    private final NodeTable nodeTable;

    /**
     * 本机节点标识（命中自身时拒绝，避免回环）
     */
    private final String localNodeId;

    /**
     * 访问令牌，可为空
     */
    private final String token;

    /**
     * 节点未声明端口时的缺省端口
     */
    private final int defaultPort;

    /**
     * HTTP 客户端
     */
    private final HttpClient httpClient;

    /**
     * 连接超时
     */
    private final Duration connectTimeout;

    /**
     * 请求超时
     */
    private final Duration requestTimeout;

    /**
     * 已提交任务 → 目标节点（状态查询必须打回同一节点）
     */
    private final Map<String, NodeMeta> submittedNodes = new ConcurrentHashMap<>();

    /**
     * 派发节点标识（随提交带给工作端，供结果写回记录来源）
     */
    private volatile String sourceNodeId;

    /**
     * 派发节点地址（随提交带给工作端，工作端完成后据此写回；空表示不写回）
     */
    private volatile String sourceUrl;

    /**
     * 派发节点本地任务台账（远端任务在本地建影子任务，状态：待接受/处理中/完成）
     */
    private volatile TaskManager shadow;

    /**
     * 设置派发节点本地任务台账（远端提交时建影子任务，供结果写回收口）。
     *
     * @param value 任务台账
     * @return 自身
     */
    public HttpTaskDispatchClient shadowTaskManager(TaskManager value) {
        this.shadow = value;
        return this;
    }

    /**
     * 设置派发节点标识。
     *
     * @param value 节点标识
     * @return 自身
     */
    public HttpTaskDispatchClient sourceNodeId(String value) {
        this.sourceNodeId = value;
        return this;
    }

    /**
     * 设置派发节点地址（工作端结果写回用）。
     *
     * @param value 如 {@code http://192.168.1.10:8082}
     * @return 自身
     */
    public HttpTaskDispatchClient sourceUrl(String value) {
        this.sourceUrl = value;
        return this;
    }

    /**
     * 构造。
     *
     * @param nodeTable      节点注册表
     * @param localNodeId    本机节点标识
     * @param token          访问令牌，可为空
     * @param defaultPort    缺省端口
     * @param timeoutMillis  连接/请求超时（毫秒）
     */
    public HttpTaskDispatchClient(NodeTable nodeTable, String localNodeId, String token,
                                  int defaultPort, long timeoutMillis) {
        this.nodeTable = nodeTable;
        this.localNodeId = localNodeId;
        this.token = token == null ? "" : token.trim();
        this.defaultPort = defaultPort > 0 ? defaultPort : 80;
        this.connectTimeout = Duration.ofMillis(timeoutMillis > 0 ? timeoutMillis : 5_000L);
        this.requestTimeout = Duration.ofMillis(timeoutMillis > 0 ? timeoutMillis : 15_000L);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 提交到远端节点。
     *
     * @param request 派发请求
     * @return 任务标识
     */
    @Override
    public String submit(TaskDispatchRequest request) {
        NodeMeta node = resolveNode(request);
        if (node == null) {
            throw new IllegalStateException("没有可用的工作端节点");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskType", request.taskType());
        body.put("payload", request.payload());
        body.put("tags", request.tags());
        body.put("timeoutMs", request.timeoutMs());
        body.put("maxRetries", request.maxRetries());
        body.put("priority", request.priority().name());
        body.put("strategy", request.strategy().name());
        body.put("traceId", request.traceId());
        if (request.idempotencyKey() != null) {
            body.put("idempotencyKey", request.idempotencyKey());
        }
        String srcNode = request.sourceNodeId() != null ? request.sourceNodeId() : sourceNodeId;
        String srcUrl = request.sourceUrl() != null ? request.sourceUrl() : sourceUrl;
        if (srcNode != null && !srcNode.isBlank()) {
            body.put("sourceNodeId", srcNode);
        }
        if (srcUrl != null && !srcUrl.isBlank()) {
            body.put("sourceUrl", srcUrl);
        }
        HttpRequest httpRequest = newRequest(baseUrl(node) + SUBMIT_PATH)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body), StandardCharsets.UTF_8))
                .build();
        Map<String, Object> response = send(httpRequest, "提交任务失败");
        Object taskId = response == null ? null : response.get("taskId");
        if (taskId == null) {
            Object data = response == null ? null : response.get("data");
            if (data instanceof Map<?, ?> dataMap) {
                taskId = dataMap.get("taskId");
            }
        }
        if (taskId == null || String.valueOf(taskId).isBlank()) {
            throw new IllegalStateException("工作端未返回任务标识");
        }
        String actualTaskId = String.valueOf(taskId);
        submittedNodes.put(actualTaskId, node);
        registerShadow(request, actualTaskId);
        return actualTaskId;
    }

    /**
     * 在派发节点本地建「影子任务」，使派发侧也有 待接受 → 处理中 → 完成 的台账与持久化。
     *
     * <p>收到工作端写回结果后由控制器 {@code handleResult} 收口；超时宽限 30 秒，
     * 执行超时以工作端为准。</p>
     *
     * @param request 派发请求
     * @param taskId  工作端返回的任务标识
     */
    private void registerShadow(TaskDispatchRequest request, String taskId) {
        TaskManager manager = shadow;
        if (manager == null) {
            return;
        }
        if (manager.getTask(taskId) != null) {
            return;
        }
        Task<String> mirror = Task.<String>builder()
                .taskId(taskId)
                .traceId(request.traceId() == null ? taskId : request.traceId())
                .taskType(request.taskType())
                .payload(request.payload())
                .tags(request.tags())
                .timeoutMs(request.timeoutMs() + 30_000L)
                .maxRetries(request.maxRetries())
                .priority(request.priority())
                .sourceNodeId(sourceNodeId)
                .build();
        manager.addTask(mirror, null);
        // 已受理（工作端返回 200 + taskId）即进入「处理中」
        manager.updateStatus(taskId, TaskStatus.RUNNING);
    }

    /**
     * 查询远端任务状态。
     *
     * @param taskId 任务标识
     * @return 快照
     */
    @Override
    public TaskDispatchResult status(String taskId) {
        NodeMeta node = resolveSubmittedNode(taskId);
        if (node == null) {
            return TaskDispatchResult.unknown(taskId);
        }
        HttpRequest httpRequest = newRequest(baseUrl(node) + TASK_PATH + taskId)
                .GET()
                .build();
        Map<String, Object> response = send(httpRequest, "查询任务状态失败");
        if (response == null) {
            return TaskDispatchResult.unknown(taskId);
        }
        Object statusValue = response.get("status");
        TaskStatus status = parseStatus(statusValue);
        Map<?, ?> resultMap = response.get("result") instanceof Map<?, ?> map ? map : null;
        String data = resultMap == null ? null : stringOf(resultMap.get("data"));
        String error = resultMap == null ? null : stringOf(resultMap.get("errorMessage"));
        String worker = resultMap == null ? null : stringOf(resultMap.get("workerNodeId"));
        long duration = resultMap == null ? 0L : longOf(resultMap.get("durationMs"), 0L);
        boolean terminal = status == TaskStatus.SUCCESS || status == TaskStatus.FAILED
                || status == TaskStatus.TIMEOUT || status == TaskStatus.CANCELLED;
        boolean success = terminal && status == TaskStatus.SUCCESS;
        if (terminal) {
            submittedNodes.remove(taskId);
        }
        return new TaskDispatchResult(taskId, status == null ? null : status.name(),
                terminal, success, data, error, worker, duration);
    }

    /**
     * 取消远端任务。
     *
     * @param taskId 任务标识
     * @return 已受理返回 true
     */
    @Override
    public boolean cancel(String taskId) {
        NodeMeta node = resolveSubmittedNode(taskId);
        if (node == null) {
            return false;
        }
        HttpRequest httpRequest = newRequest(baseUrl(node) + TASK_PATH + taskId + "/cancel")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        Map<String, Object> response = send(httpRequest, "取消任务失败");
        return response != null && Boolean.parseBoolean(String.valueOf(response.get("success")));
    }

    /**
     * 是否存在可用的远端目标节点（供路由客户端判断）。
     *
     * @param request 派发请求
     * @return 可用返回 true
     */
    public boolean canHandle(TaskDispatchRequest request) {
        if (!request.remote() && request.targetNodeId() == null
                && (request.tags() == null || request.tags().isEmpty())) {
            return false;
        }
        return resolveNode(request) != null;
    }

    /**
     * 解析目标节点。
     *
     * @param request 派发请求
     * @return 节点；无可选返回 null
     */
    private NodeMeta resolveNode(TaskDispatchRequest request) {
        if (request.targetNodeId() != null) {
            NodeMeta node = nodeTable.getNode(request.targetNodeId());
            return node != null && node.isOnline() && !isSelf(node) ? node : null;
        }
        List<NodeMeta> candidates = nodeTable.matchByTags(request.tags()).stream()
                .filter(node -> !isSelf(node))
                .toList();
        NodeMeta node = nodeTable.select(candidates, request.strategy());
        return node == null || node.isOnline() ? node : null;
    }

    /**
     * 解析任务实际的提交节点。
     *
     * @param taskId 任务标识
     * @return 节点；未记录时回落当前第一个在线节点
     */
    private NodeMeta resolveSubmittedNode(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return null;
        }
        NodeMeta node = submittedNodes.get(taskId);
        if (node != null) {
            return node;
        }
        return nodeTable.getAllNodes().stream().findFirst().orElse(null);
    }

    /**
     * 是否本机节点。
     *
     * @param node 节点
     * @return 本机返回 true
     */
    private boolean isSelf(NodeMeta node) {
        return localNodeId != null && !localNodeId.isBlank() && localNodeId.equals(node.getNodeId());
    }

    /**
     * 节点地址。
     *
     * @param node 节点
     * @return 基址
     */
    private String baseUrl(NodeMeta node) {
        int port = node.getPort() > 0 ? node.getPort() : defaultPort;
        String host = node.getHost() == null || node.getHost().isBlank() ? "127.0.0.1" : node.getHost();
        return "http://" + host + ":" + port;
    }

    /**
     * 构造请求（带可选令牌）。
     *
     * @param url 地址
     * @return 请求构造器
     */
    private HttpRequest.Builder newRequest(String url) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(requestTimeout)
                // 宿主的爬虫 UA 嗅探会拦掉 JDK 默认的 "Java-http-client/x"（403 请求被识别为爬虫客户端），
                // 机器入口必须带一个稳定的非机器人 UA，否则远端派发在启用了该守卫的宿主上恒失败。
                .header("User-Agent", DEFAULT_USER_AGENT);
        if (!token.isEmpty()) {
            builder.header("X-Task-Token", token);
        }
        return builder;
    }

    /**
     * 发送并解析 JSON 响应。
     *
     * @param request 请求
     * @param errorPrefix 失败前缀
     * @return 响应体，失败返回 null
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> send(HttpRequest request, String errorPrefix) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException(errorPrefix + ": HTTP " + response.statusCode());
            }
            if (response.body() == null || response.body().isBlank()) {
                return null;
            }
            return Json.fromJson(response.body(), Map.class);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(errorPrefix + ": 请求被中断", interrupted);
        } catch (IllegalStateException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException(errorPrefix + ": " + error.getMessage(), error);
        }
    }

    /**
     * 解析状态。
     *
     * @param value 原值
     * @return 状态，无法识别返回 null
     */
    private static TaskStatus parseStatus(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return TaskStatus.valueOf(String.valueOf(value).trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /**
     * 转字符串。
     *
     * @param value 原值
     * @return 字符串或 null
     */
    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 转长整型。
     *
     * @param value 原值
     * @param defaultValue 缺省值
     * @return 长整型
     */
    private static long longOf(Object value, long defaultValue) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
