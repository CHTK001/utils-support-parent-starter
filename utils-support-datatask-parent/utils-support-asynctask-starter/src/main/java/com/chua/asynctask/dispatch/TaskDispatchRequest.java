package com.chua.asynctask.dispatch;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.taskdistribution.strategy.DispatchStrategy;
import com.chua.common.support.taskdistribution.task.TaskPriority;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 派发请求（把一次任务交给任务分发框架执行）。
 *
 * <p>只描述「派发什么、派到哪、等多久」，不持有执行器与传输：
 * 具体走本机还是远端由 {@link TaskDispatchClient} 决定。</p>
 *
 * @param taskType       目标工作端执行器类型（对应 {@code TaskExecutor.taskType()}）
 * @param payload        业务负载（任意文本，通常为 JSON）
 * @param tags           节点能力标签，按标签匹配工作端
 * @param timeoutMs      工作端执行超时（毫秒）
 * @param maxRetries     失败最大重试次数
 * @param priority       派发优先级
 * @param strategy       多节点选择策略
 * @param remote         是否允许路由到远端节点（{@code false} 时只有显式目标/标签才走远端）
 * @param targetNodeId   指定工作端节点标识，空表示按标签/策略选择
 * @param traceId        链路标识，空由客户端生成
 * @param idempotencyKey 幂等键：发布端重试复用同键，工作端先查同键已有任务再决定是否新建，避免重复建任务
 * @param waitTimeoutMs  等待结果的超时（毫秒），只影响客户端等待，不影响工作端执行
 * @param sourceNodeId   派发节点标识（工作端据此记录结果来源）
 * @param sourceUrl      派发节点地址（工作端执行完成后据此写回结果；空表示不写回）
 * @since 4.0.0.51
 * @author CH
 */
public record TaskDispatchRequest(
        String taskType,
        String payload,
        Map<String, String> tags,
        long timeoutMs,
        int maxRetries,
        TaskPriority priority,
        DispatchStrategy strategy,
        boolean remote,
        String targetNodeId,
        String traceId,
        String idempotencyKey,
        long waitTimeoutMs,
        String sourceNodeId,
        String sourceUrl) {

    /**
     * 紧凑构造器：补默认值并校验必填项。
     */
    public TaskDispatchRequest {
        if (taskType == null || taskType.isBlank()) {
            throw new IllegalArgumentException("taskType 不能为空");
        }
        taskType = taskType.trim();
        payload = payload == null ? "" : payload;
        tags = tags == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(tags));
        timeoutMs = timeoutMs > 0 ? timeoutMs : 30_000L;
        maxRetries = Math.max(maxRetries, 0);
        priority = priority == null ? TaskPriority.MEDIUM : priority;
        strategy = strategy == null ? DispatchStrategy.ROUND : strategy;
        targetNodeId = blankToNull(targetNodeId);
        traceId = blankToNull(traceId);
        idempotencyKey = blankToNull(idempotencyKey);
        waitTimeoutMs = waitTimeoutMs > 0 ? waitTimeoutMs : timeoutMs;
        sourceNodeId = blankToNull(sourceNodeId);
        sourceUrl = blankToNull(sourceUrl);
    }

    /**
     * 兼容构造器（无幂等键）。
     *
     * @param taskType      执行器类型
     * @param payload       业务负载
     * @param tags          节点标签
     * @param timeoutMs     执行超时
     * @param maxRetries    最大重试次数
     * @param priority      优先级
     * @param strategy      多节点选择策略
     * @param remote        是否允许路由到远端
     * @param targetNodeId  指定工作端节点标识
     * @param traceId       链路标识
     * @param waitTimeoutMs 等待超时
     */
    public TaskDispatchRequest(String taskType, String payload, Map<String, String> tags, long timeoutMs,
                               int maxRetries, TaskPriority priority, DispatchStrategy strategy, boolean remote,
                               String targetNodeId, String traceId, long waitTimeoutMs) {
        this(taskType, payload, tags, timeoutMs, maxRetries, priority, strategy, remote, targetNodeId, traceId,
                null, waitTimeoutMs, null, null);
    }

    /**
     * 兼容构造器（无派发节点来源信息）。
     *
     * @param taskType       执行器类型
     * @param payload        业务负载
     * @param tags           节点标签
     * @param timeoutMs      执行超时
     * @param maxRetries     最大重试次数
     * @param priority       优先级
     * @param strategy       多节点选择策略
     * @param remote         是否允许路由到远端
     * @param targetNodeId   指定工作端节点标识
     * @param traceId        链路标识
     * @param idempotencyKey 幂等键
     * @param waitTimeoutMs  等待超时
     */
    public TaskDispatchRequest(String taskType, String payload, Map<String, String> tags, long timeoutMs,
                               int maxRetries, TaskPriority priority, DispatchStrategy strategy, boolean remote,
                               String targetNodeId, String traceId, String idempotencyKey, long waitTimeoutMs) {
        this(taskType, payload, tags, timeoutMs, maxRetries, priority, strategy, remote, targetNodeId, traceId,
                idempotencyKey, waitTimeoutMs, null, null);
    }

    /**
     * 构造器。
     *
     * @param taskType 执行器类型
     * @return 构造器
     */
    public static Builder builder(String taskType) {
        return new Builder(taskType);
    }

    /**
     * 从 JSON 解析派发请求（远程提交与 {@code dispatch} 任务类型共用）。
     *
     * @param json JSON 文本
     * @return 派发请求
     * @throws IllegalArgumentException JSON 缺失 taskType 或格式非法
     */
    @SuppressWarnings("unchecked")
    public static TaskDispatchRequest fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("派发参数不能为空");
        }
        Map<String, Object> map = Json.fromJson(json, Map.class);
        if (map == null) {
            throw new IllegalArgumentException("派发参数不是合法 JSON 对象");
        }
        Object rawTags = map.get("tags");
        Map<String, String> tags = new LinkedHashMap<>();
        if (rawTags instanceof Map<?, ?> source) {
            source.forEach((key, value) -> {
                if (key != null && value != null) {
                    tags.put(String.valueOf(key), String.valueOf(value));
                }
            });
        }
        return new TaskDispatchRequest(
                stringOf(map.get("taskType")),
                stringOf(map.get("payload")),
                tags,
                longOf(map.get("timeoutMs"), 30_000L),
                (int) longOf(map.get("maxRetries"), 3L),
                priorityOf(map.get("priority")),
                strategyOf(map.get("strategy")),
                booleanOf(map.get("remote")),
                firstNonBlank(stringOf(map.get("targetNodeId")), stringOf(map.get("nodeId"))),
                stringOf(map.get("traceId")),
                firstNonBlank(stringOf(map.get("idempotencyKey")), stringOf(map.get("idempotentKey"))),
                longOf(map.get("waitTimeoutMs"), 0L),
                firstNonBlank(stringOf(map.get("sourceNodeId")), stringOf(map.get("dispatcherNodeId"))),
                firstNonBlank(stringOf(map.get("sourceUrl")), stringOf(map.get("dispatcherUrl"))));
    }

    /**
     * 空串转 null。
     *
     * @param value 原值
     * @return 非空原值或 null
     */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 取第一个非空白值。
     *
     * @param values 候选
     * @return 第一个非空白值或 null
     */
    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /**
     * 取字符串值。
     *
     * @param value 原值
     * @return 字符串或 null
     */
    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 取长整型值。
     *
     * @param value        原值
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
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    /**
     * 解析优先级，非法值回落 MEDIUM。
     *
     * @param value 原值
     * @return 优先级
     */
    private static TaskPriority priorityOf(Object value) {
        if (value == null) {
            return TaskPriority.MEDIUM;
        }
        try {
            return TaskPriority.valueOf(String.valueOf(value).trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return TaskPriority.MEDIUM;
        }
    }

    /**
     * 解析派发策略，非法值回落 ROUND。
     *
     * @param value 原值
     * @return 策略
     */
    private static DispatchStrategy strategyOf(Object value) {
        if (value == null) {
            return DispatchStrategy.ROUND;
        }
        try {
            return DispatchStrategy.valueOf(String.valueOf(value).trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return DispatchStrategy.ROUND;
        }
    }

    /**
     * 解析布尔值。
     *
     * @param value 原值
     * @return 布尔值，缺省 false
     */
    private static boolean booleanOf(Object value) {
        return value instanceof Boolean bool ? bool : value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    /**
     * 派发请求构造器。
     *
     * @since 4.0.0.51
     * @author CH
     */
    public static final class Builder {

        /**
         * 执行器类型
         */
        private final String taskType;

        /**
         * 业务负载
         */
        private String payload;

        /**
         * 节点标签
         */
        private Map<String, String> tags = Map.of();

        /**
         * 执行超时
         */
        private long timeoutMs = 30_000L;

        /**
         * 最大重试
         */
        private int maxRetries = 3;

        /**
         * 优先级
         */
        private TaskPriority priority = TaskPriority.MEDIUM;

        /**
         * 派发策略
         */
        private DispatchStrategy strategy = DispatchStrategy.ROUND;

        /**
         * 是否允许路由到远端
         */
        private boolean remote;

        /**
         * 目标节点
         */
        private String targetNodeId;

        /**
         * 链路标识
         */
        private String traceId;

        /**
         * 幂等键
         */
        private String idempotencyKey;

        /**
         * 等待超时
         */
        private long waitTimeoutMs;

        /**
         * 派发节点标识
         */
        private String sourceNodeId;

        /**
         * 派发节点地址（结果写回用）
         */
        private String sourceUrl;

        /**
         * 构造。
         *
         * @param taskType 执行器类型
         */
        private Builder(String taskType) {
            this.taskType = taskType;
        }

        /**
         * 设置业务负载。
         *
         * @param value 负载
         * @return 构造器
         */
        public Builder payload(String value) {
            this.payload = value;
            return this;
        }

        /**
         * 设置节点标签。
         *
         * @param value 标签
         * @return 构造器
         */
        public Builder tags(Map<String, String> value) {
            this.tags = value;
            return this;
        }

        /**
         * 设置执行超时。
         *
         * @param value 毫秒
         * @return 构造器
         */
        public Builder timeoutMs(long value) {
            this.timeoutMs = value;
            return this;
        }

        /**
         * 设置最大重试。
         *
         * @param value 次数
         * @return 构造器
         */
        public Builder maxRetries(int value) {
            this.maxRetries = value;
            return this;
        }

        /**
         * 设置优先级。
         *
         * @param value 优先级
         * @return 构造器
         */
        public Builder priority(TaskPriority value) {
            this.priority = value;
            return this;
        }

        /**
         * 设置派发策略。
         *
         * @param value 策略
         * @return 构造器
         */
        public Builder strategy(DispatchStrategy value) {
            this.strategy = value;
            return this;
        }

        /**
         * 设置是否允许路由到远端（{@code true} 时无显式目标也按策略选工作端）。
         *
         * @param value 是否允许
         * @return 构造器
         */
        public Builder remote(boolean value) {
            this.remote = value;
            return this;
        }

        /**
         * 设置目标节点。
         *
         * @param value 节点标识
         * @return 构造器
         */
        public Builder targetNodeId(String value) {
            this.targetNodeId = value;
            return this;
        }

        /**
         * 设置链路标识。
         *
         * @param value 标识
         * @return 构造器
         */
        public Builder traceId(String value) {
            this.traceId = value;
            return this;
        }

        /**
         * 设置幂等键（发布端重试复用同键，工作端据此去重）。
         *
         * @param value 键
         * @return 构造器
         */
        public Builder idempotencyKey(String value) {
            this.idempotencyKey = value;
            return this;
        }

        /**
         * 设置等待超时。
         *
         * @param value 毫秒
         * @return 构造器
         */
        public Builder waitTimeoutMs(long value) {
            this.waitTimeoutMs = value;
            return this;
        }

        /**
         * 设置派发节点标识。
         *
         * @param value 节点标识
         * @return 构造器
         */
        public Builder sourceNodeId(String value) {
            this.sourceNodeId = value;
            return this;
        }

        /**
         * 设置派发节点地址（工作端结果写回用）。
         *
         * @param value 地址
         * @return 构造器
         */
        public Builder sourceUrl(String value) {
            this.sourceUrl = value;
            return this;
        }

        /**
         * 构造。
         *
         * @return 派发请求
         */
        public TaskDispatchRequest build() {
            return new TaskDispatchRequest(taskType, payload, tags, timeoutMs, maxRetries,
                    priority, strategy, remote, targetNodeId, traceId, idempotencyKey, waitTimeoutMs,
                    sourceNodeId, sourceUrl);
        }
    }
}
