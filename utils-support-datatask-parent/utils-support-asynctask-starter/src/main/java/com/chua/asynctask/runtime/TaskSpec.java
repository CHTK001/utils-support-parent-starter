package com.chua.asynctask.runtime;

import com.chua.asynctask.spi.TaskHandler;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 任务规格（提交入参，不可变）。
 *
 * <p>语义定版（容易理解歪的四条）：</p>
 * <ul>
 *   <li><b>重播 ≠ 重试</b>：{@code replay} 是计划内重复执行次数（埋点、补偿、幂等验证），
 *       不是失败补救；失败补救由调度器（如 job 的 failRetry）决定是否再次提交新任务。</li>
 *   <li><b>冷却</b>是两次执行之间的最小间隔，冷却期内任务状态为 {@code COOLING}，不阻塞线程。</li>
 *   <li><b>nextTaskId</b> 在当前任务成功后才派生，继承 {@code taskTraceId}，链深由 {@code maxDepth} 兜底。</li>
 *   <li><b>exclusiveKey</b> 是互斥键：同键已有任务在跑时按 {@code onConflict} 跳过或拒绝。</li>
 * </ul>
 *
 * @param taskId        任务标识，为空时由引擎生成
 * @param handler       注册的处理器名（与 {@code inlineHandler} 二选一）
 * @param inlineHandler 内联处理器（适配器/脚本任务用，与 {@code handler} 二选一）
 * @param param         业务参数（JSON 原文，处理器自行解析）
 * @param delay         延迟多久后才进入执行（空表示立即入队）
 * @param timeout       单轮执行超时，空表示不限
 * @param coolDown      两次执行之间的最小间隔，空或 0 表示不冷却
 * @param coolDownScope 冷却作用域
 * @param exclusiveKey  互斥键，空表示不互斥
 * @param onConflict    互斥冲突策略
 * @param handlerConcurrency 单处理器并发上限，0 表示只受全局名额约束
 * @param idempotencyKey 幂等键：同键已有未完成任务时按 {@code onConflict} 跳过/拒绝
 * @param nextTaskId    完成后自动派发的下一个任务（处理器名）
 * @param replay        重播次数，默认 1（执行一次）
 * @param replayOnFailure 某轮失败后是否继续后续轮次，默认 false
 * @param taskTraceId   链路标识，空则新建；派生任务继承
 * @param parentTaskId  父任务标识
 * @param pipelineId    过滤器链标识，空走 default 链
 * @param maxDepth      任务链最大深度，默认 32
 * @param tags          标签（查询与过滤器匹配用）
 * @since 4.0.0.51
 * @author CH
 */
public record TaskSpec(
        String taskId,
        String handler,
        TaskHandler inlineHandler,
        TaskScript script,
        String param,
        Duration delay,
        Instant at,
        Duration timeout,
        Duration coolDown,
        CooldownScope coolDownScope,
        String exclusiveKey,
        OnConflict onConflict,
        int handlerConcurrency,
        String idempotencyKey,
        String nextTaskId,
        int replay,
        boolean replayOnFailure,
        String taskTraceId,
        String parentTaskId,
        String pipelineId,
        int maxDepth,
        Set<String> tags) {

    /**
     * 默认任务链最大深度。
     */
    public static final int DEFAULT_MAX_DEPTH = 32;

    /**
     * 紧凑构造器：补默认值并做必要校验。
     */
    public TaskSpec {
        if ((handler == null || handler.isBlank()) && inlineHandler == null && script == null) {
            throw new IllegalArgumentException("handler / inlineHandler / script 必须提供其一");
        }
        if (inlineHandler != null && inlineHandler.name() == null) {
            throw new IllegalArgumentException("inlineHandler.name() 不能为空");
        }
        taskId = blankToNull(taskId);
        handler = blankToNull(handler);
        if (script != null && (script.engine() == null || script.engine().isBlank())) {
            throw new IllegalArgumentException("脚本引擎不能为空");
        }
        if (script != null && (script.source() == null || script.source().isBlank())) {
            throw new IllegalArgumentException("脚本正文不能为空");
        }
        param = param == null ? "" : param;
        delay = delay == null || delay.isNegative() || delay.isZero() ? null : delay;
        at = at == null ? null : at;
        if (delay != null && at != null) {
            throw new IllegalArgumentException("delay 与 at 只能提供其一（相对延迟或绝对时刻）");
        }
        timeout = timeout == null || timeout.isNegative() || timeout.isZero() ? null : timeout;
        coolDown = coolDown == null || coolDown.isNegative() || coolDown.isZero() ? null : coolDown;
        coolDownScope = coolDownScope == null ? CooldownScope.TASK : coolDownScope;
        exclusiveKey = blankToNull(exclusiveKey);
        onConflict = onConflict == null ? OnConflict.SKIP : onConflict;
        handlerConcurrency = Math.max(handlerConcurrency, 0);
        idempotencyKey = blankToNull(idempotencyKey);
        nextTaskId = blankToNull(nextTaskId);
        replay = replay < 1 ? 1 : replay;
        taskTraceId = blankToNull(taskTraceId);
        parentTaskId = blankToNull(parentTaskId);
        pipelineId = blankToNull(pipelineId);
        maxDepth = maxDepth <= 0 ? DEFAULT_MAX_DEPTH : maxDepth;
        tags = tags == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(tags));
    }

    /**
     * 处理器名（内联处理器取其名称）。
     *
     * @return 名称
     */
    public String handlerName() {
        if (handler != null) {
            return handler;
        }
        if (inlineHandler != null) {
            return inlineHandler.name();
        }
        return "script:" + script.engine();
    }

    /**
     * 冷却键：按作用域取 taskId 或处理器名。
     *
     * @param actualTaskId 实际任务标识（taskId 为空时由引擎生成）
     * @return 冷却键
     */
    public String cooldownKey(String actualTaskId) {
        return coolDownScope == CooldownScope.HANDLER ? "handler:" + handlerName() : "task:" + actualTaskId;
    }

    /**
     * 计划执行时刻。
     *
     * @param createdAt 受理时间
     * @return 毫秒时间戳；无延迟返回 0
     */
    public long planAtMillis(long createdAt) {
        if (at != null) {
            return at.toEpochMilli();
        }
        return delay == null ? 0L : createdAt + delay.toMillis();
    }

    /**
     * 等待时长（提交时计算）。
     *
     * @param now 当前时刻
     * @return 毫秒；0 表示立即执行（含 at 已过期的情形——时间轮下一拍补触发）
     */
    public long waitMillis(long now) {
        if (at != null) {
            return Math.max(at.toEpochMilli() - now, 0L);
        }
        return delay == null ? 0L : delay.toMillis();
    }

    /**
     * 构造器。
     *
     * @param handler 处理器名
     * @return 构造器
     */
    public static Builder builder(String handler) {
        return new Builder().handler(handler);
    }

    /**
     * 构造器（内联处理器）。
     *
     * @param handler 内联处理器
     * @return 构造器
     */
    public static Builder builder(TaskHandler handler) {
        return new Builder().inlineHandler(handler);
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
     * 任务规格构造器（字段多，避免调用方堆位置参数）。
     *
     * @since 4.0.0.51
     * @author CH
     */
    public static final class Builder {

        /**
         * 任务标识
         */
        private String taskId;

        /**
         * 处理器名
         */
        private String handler;

        /**
         * 内联处理器
         */
        private TaskHandler inlineHandler;

        /**
         * 脚本任务
         */
        private TaskScript script;

        /**
         * 业务参数
         */
        private String param;

        /**
         * 延迟
         */
        private Duration delay;

        /**
         * 绝对执行时刻
         */
        private Instant at;

        /**
         * 超时
         */
        private Duration timeout;

        /**
         * 冷却
         */
        private Duration coolDown;

        /**
         * 冷却作用域
         */
        private CooldownScope coolDownScope = CooldownScope.TASK;

        /**
         * 互斥键
         */
        private String exclusiveKey;

        /**
         * 冲突策略
         */
        private OnConflict onConflict = OnConflict.SKIP;

        /**
         * 单处理器并发上限
         */
        private int handlerConcurrency;

        /**
         * 幂等键
         */
        private String idempotencyKey;

        /**
         * 下一个任务
         */
        private String nextTaskId;

        /**
         * 重播次数
         */
        private int replay = 1;

        /**
         * 失败是否继续重播
         */
        private boolean replayOnFailure;

        /**
         * 链路标识
         */
        private String taskTraceId;

        /**
         * 父任务
         */
        private String parentTaskId;

        /**
         * 过滤器链标识
         */
        private String pipelineId;

        /**
         * 链深上限
         */
        private int maxDepth = DEFAULT_MAX_DEPTH;

        /**
         * 标签
         */
        private Set<String> tags = Set.of();

        /**
         * 设置任务标识。
         *
         * @param value 标识
         * @return 构造器
         */
        public Builder taskId(String value) {
            this.taskId = value;
            return this;
        }

        /**
         * 设置处理器名。
         *
         * @param value 名称
         * @return 构造器
         */
        public Builder handler(String value) {
            this.handler = value;
            return this;
        }

        /**
         * 设置内联处理器。
         *
         * @param value 处理器
         * @return 构造器
         */
        public Builder inlineHandler(TaskHandler value) {
            this.inlineHandler = value;
            return this;
        }

        /**
         * 设置脚本任务。
         *
         * @param value 脚本定义
         * @return 构造器
         */
        public Builder script(TaskScript value) {
            this.script = value;
            return this;
        }

        /**
         * 设置脚本任务。
         *
         * @param engine 引擎名
         * @param source 正文
         * @return 构造器
         */
        public Builder script(String engine, String source) {
            this.script = new TaskScript(engine, source);
            return this;
        }

        /**
         * 设置业务参数。
         *
         * @param value 参数
         * @return 构造器
         */
        public Builder param(String value) {
            this.param = value;
            return this;
        }

        /**
         * 设置延迟执行。
         *
         * @param value 延迟
         * @return 构造器
         */
        public Builder delay(Duration value) {
            this.delay = value;
            return this;
        }

        /**
         * 设置延迟毫秒。
         *
         * @param millis 毫秒
         * @return 构造器
         */
        public Builder delayMillis(long millis) {
            this.delay = millis > 0 ? Duration.ofMillis(millis) : null;
            return this;
        }

        /**
         * 设置绝对执行时刻（与 {@link #delay} 互斥）。
         *
         * @param value 时刻
         * @return 构造器
         */
        public Builder at(Instant value) {
            this.at = value;
            return this;
        }

        /**
         * 设置超时。
         *
         * @param value 超时
         * @return 构造器
         */
        public Builder timeout(Duration value) {
            this.timeout = value;
            return this;
        }

        /**
         * 设置超时毫秒。
         *
         * @param millis 毫秒
         * @return 构造器
         */
        public Builder timeoutMillis(long millis) {
            this.timeout = millis > 0 ? Duration.ofMillis(millis) : null;
            return this;
        }

        /**
         * 设置冷却。
         *
         * @param value 冷却
         * @return 构造器
         */
        public Builder coolDown(Duration value) {
            this.coolDown = value;
            return this;
        }

        /**
         * 设置冷却作用域。
         *
         * @param value 作用域
         * @return 构造器
         */
        public Builder coolDownScope(CooldownScope value) {
            this.coolDownScope = value;
            return this;
        }

        /**
         * 设置互斥键。
         *
         * @param value 键
         * @return 构造器
         */
        public Builder exclusiveKey(String value) {
            this.exclusiveKey = value;
            return this;
        }

        /**
         * 设置冲突策略。
         *
         * @param value 策略
         * @return 构造器
         */
        public Builder onConflict(OnConflict value) {
            this.onConflict = value;
            return this;
        }

        /**
         * 设置单处理器并发上限（0 = 不限）。
         *
         * @param value 上限
         * @return 构造器
         */
        public Builder handlerConcurrency(int value) {
            this.handlerConcurrency = Math.max(value, 0);
            return this;
        }

        /**
         * 设置幂等键（同键有未完成任务时按冲突策略处理）。
         *
         * @param value 键
         * @return 构造器
         */
        public Builder idempotencyKey(String value) {
            this.idempotencyKey = value;
            return this;
        }

        /**
         * 设置下一个任务。
         *
         * @param value 处理器名
         * @return 构造器
         */
        public Builder nextTaskId(String value) {
            this.nextTaskId = value;
            return this;
        }

        /**
         * 设置重播次数。
         *
         * @param value 次数
         * @return 构造器
         */
        public Builder replay(int value) {
            this.replay = value;
            return this;
        }

        /**
         * 设置失败是否继续重播。
         *
         * @param value 是否继续
         * @return 构造器
         */
        public Builder replayOnFailure(boolean value) {
            this.replayOnFailure = value;
            return this;
        }

        /**
         * 设置链路标识。
         *
         * @param value 标识
         * @return 构造器
         */
        public Builder taskTraceId(String value) {
            this.taskTraceId = value;
            return this;
        }

        /**
         * 设置父任务。
         *
         * @param value 父任务标识
         * @return 构造器
         */
        public Builder parentTaskId(String value) {
            this.parentTaskId = value;
            return this;
        }

        /**
         * 设置过滤器链标识。
         *
         * @param value 链标识
         * @return 构造器
         */
        public Builder pipelineId(String value) {
            this.pipelineId = value;
            return this;
        }

        /**
         * 设置链深上限。
         *
         * @param value 上限
         * @return 构造器
         */
        public Builder maxDepth(int value) {
            this.maxDepth = value;
            return this;
        }

        /**
         * 设置标签。
         *
         * @param value 标签
         * @return 构造器
         */
        public Builder tags(Set<String> value) {
            this.tags = value;
            return this;
        }

        /**
         * 构造。
         *
         * @return 规格
         */
        public TaskSpec build() {
            return new TaskSpec(taskId, handler, inlineHandler, script, param, delay, at, timeout, coolDown,
                    coolDownScope, exclusiveKey, onConflict, handlerConcurrency, idempotencyKey,
                    nextTaskId, replay, replayOnFailure, taskTraceId, parentTaskId, pipelineId,
                    maxDepth, tags);
        }
    }
}
