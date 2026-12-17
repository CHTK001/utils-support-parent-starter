package com.chua.common.support.task.idempotent;

import com.chua.common.support.spi.ServiceProvider;
import reactor.core.Disposable;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 幂等流门面。
 *
 * <pre>{@code
 * IdempotentFlow.of("order:pay").ttl(Duration.ofMinutes(10)).execute(requestId, () -> pay(requestId));
 * }</pre>
 *
 * <p>{@link #of(String)} 的 name 表示一类幂等场景，不是单次幂等键；同名 Flow 在进程内静态单例，
 * 避免每次请求重新解析提供者。真正的幂等键由 {@code execute(key, action)} 传入。</p>
 *
 * <p>执行语义：抢占成功才执行任务；抢占失败（重复/处理中）返回 {@code null}，
 * 由调用方读取当前状态作为幂等响应。任务成功标记完成，失败释放抢占以允许重试。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class IdempotentFlow {

    /** 按名称缓存的 Flow 单例 */
    private static final Map<String, IdempotentFlow> FLOWS = new ConcurrentHashMap<>();

    /** 场景名称 */
    private final String name;

    /** 记录有效期，默认 10 分钟 */
    private Duration ttl = Duration.ofMinutes(10);

    /** 显式指定的提供者 */
    private volatile IdempotentProvider provider;

    private IdempotentFlow(String name) {
        this.name = name;
    }

    /**
     * 按名称获取幂等流单例。名称相同返回同一实例。
     *
     * @param name 场景名称
     * @return 单例门面
     */
    public static IdempotentFlow of(String name) {
        String key = name == null || name.isBlank() ? "default" : name.trim();
        return FLOWS.computeIfAbsent(key, IdempotentFlow::new);
    }

    /**
     * 设置记录有效期。
     *
     * @param ttl 有效期；空/零/负数忽略
     * @return this
     */
    public IdempotentFlow ttl(Duration ttl) {
        if (ttl != null && !ttl.isNegative() && !ttl.isZero()) {
            this.ttl = ttl;
        }
        return this;
    }

    /**
     * 指定提供者实例。
     *
     * @param provider 提供者
     * @return this
     */
    public IdempotentFlow provider(IdempotentProvider provider) {
        this.provider = provider;
        return this;
    }

    /**
     * 按 SPI 名指定提供者；未找到时回落默认实现。
     *
     * @param type 提供者 SPI 名（kv / lock / memory / default）
     * @return this
     */
    public IdempotentFlow provider(String type) {
        this.provider = resolve(type);
        return this;
    }

    /**
     * 在幂等保护下执行任务。
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     * @param <T>    返回值类型
     * @return 任务结果；重复或处理中返回 null
     */
    public <T> T execute(String key, Supplier<T> action) {
        IdempotentProvider target = provider != null ? provider : resolve("default");
        String idempotentKey = name + ":" + key;
        if (!target.tryAcquire(idempotentKey, ttl)) {
            return null;
        }
        boolean completed = false;
        try {
            T result = action.get();
            target.complete(idempotentKey, ttl);
            completed = true;
            return result;
        } finally {
            if (!completed) {
                target.release(idempotentKey);
            }
        }
    }

    /**
     * 无返回值任务。
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     */
    public void execute(String key, Runnable action) {
        execute(key, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 带结果与异常语义的执行（默认选项）。
     *
     * <p>异常与 {@link Error} 不再上抛（Error 默认仍上抛，见 {@link IdempotentOptions#captureErrors()}），
     * 统一由 {@link IdempotentResult} 表达；等价于 {@code executeResult(key, IdempotentOptions.defaults(), action)}。</p>
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     * @param <T>    返回值类型
     * @return 执行结果
     */
    public <T> IdempotentResult<T> executeResult(String key, Supplier<T> action) {
        return executeResult(key, IdempotentOptions.defaults(), action);
    }

    /**
     * 带结果与异常语义的执行（默认选项，无返回值）。
     *
     * @param key    业务幂等键
     * @param action 待执行任务
     * @return 执行结果
     */
    public IdempotentResult<Void> executeResult(String key, Runnable action) {
        return executeResult(key, IdempotentOptions.defaults(), action);
    }

    /**
     * 带结果与异常语义的执行（无返回值）。
     *
     * @param key     业务幂等键
     * @param options 执行选项
     * @param action  待执行任务
     * @return 执行结果
     */
    public IdempotentResult<Void> executeResult(String key, IdempotentOptions options, Runnable action) {
        return executeResult(key, options, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 带选项的执行：失败重试、事后超时判定、异常与 Error 收口。
     *
     * <p>语义要点：</p>
     * <ul>
     *   <li>抢占失败直接返回 {@link IdempotentResult.Status#DUPLICATE}，不执行动作；</li>
     *   <li>超时是<b>事后判定</b>——动作返回后才比较本次耗时，不中断正在执行的动作；</li>
     *   <li>失败/超时默认释放抢占（{@code releaseOnFailure=true}）后按 {@code attempts} 重试，
     *       重试前重新抢占，抢不到说明已被其它请求接手，返回 DUPLICATE 且不再执行；</li>
     *   <li>动作抛出 {@link Error} 且未开启 {@code captureErrors} 时，释放抢占后原样重新抛出。</li>
     * </ul>
     *
     * @param key     业务幂等键
     * @param options 执行选项，null 走默认选项
     * @param action  待执行任务
     * @param <T>     返回值类型
     * @return 执行结果
     */
    public <T> IdempotentResult<T> executeResult(String key, IdempotentOptions options, Supplier<T> action) {
        IdempotentOptions opts = options == null ? IdempotentOptions.defaults() : options;
        IdempotentProvider target = provider != null ? provider : resolve("default");
        String idempotentKey = name + ":" + key;
        long started = System.nanoTime();
        String token = target.tryAcquireWithToken(idempotentKey, ttl);
        if (token == null) {
            return IdempotentResult.duplicate(elapsedSince(started));
        }
        int attempt = 0;
        while (true) {
            attempt++;
            long attemptStarted = System.nanoTime();
            T value;
            try {
                value = action.get();
            } catch (Throwable error) {
                if (opts.releaseOnFailure()) {
                    target.releaseWithToken(idempotentKey, token);
                }
                if (error instanceof Error fatal && !opts.captureErrors()) {
                    throw rethrow(fatal);
                }
                if (!canRetry(opts, attempt)) {
                    return IdempotentResult.failed(error, attempt, elapsedSince(started));
                }
                if (!awaitBackoff(opts)) {
                    Thread.currentThread().interrupt();
                    return IdempotentResult.interrupted(
                            new IllegalStateException("重试等待被中断"), attempt, elapsedSince(started));
                }
                token = target.tryAcquireWithToken(idempotentKey, ttl);
                if (token == null) {
                    return IdempotentResult.duplicate(elapsedSince(started));
                }
                continue;
            }
            Duration cost = elapsedSince(attemptStarted);
            if (opts.limited() && cost.compareTo(opts.timeout()) > 0) {
                TimeoutException timeout = new TimeoutException(
                        "耗时 " + cost.toMillis() + "ms 超出预算 " + opts.timeout().toMillis() + "ms");
                if (opts.releaseOnFailure()) {
                    target.releaseWithToken(idempotentKey, token);
                }
                if (!canRetry(opts, attempt)) {
                    return IdempotentResult.timedOut(value, timeout, attempt, elapsedSince(started));
                }
                if (!awaitBackoff(opts)) {
                    Thread.currentThread().interrupt();
                    return IdempotentResult.timedOut(value, timeout, attempt, elapsedSince(started));
                }
                token = target.tryAcquireWithToken(idempotentKey, ttl);
                if (token == null) {
                    return IdempotentResult.duplicate(elapsedSince(started));
                }
                continue;
            }
            if (!target.completeWithToken(idempotentKey, token, ttl)) {
                // 令牌已失效：抢占过期后被其它请求接手，本次结果不得标记完成
                return IdempotentResult.superseded(value, elapsedSince(started));
            }
            return IdempotentResult.succeeded(value, attempt, elapsedSince(started));
        }
    }

    /**
     * 链式构建一次执行（有返回值）。链式状态只属于本次构建，不写回本单例。
     *
     * @param action 待执行任务
     * @param <T>    返回值类型
     * @return 构建器
     */
    public <T> IdempotentExecuteBuilder<T> executeBuilder(Supplier<T> action) {
        return new IdempotentExecuteBuilder<>(this, action);
    }

    /**
     * 链式构建一次执行（无返回值）。
     *
     * @param action 待执行任务
     * @return 构建器
     */
    public IdempotentExecuteBuilder<Void> executeBuilder(Runnable action) {
        return new IdempotentExecuteBuilder<>(this, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 异步执行（默认选项）。
     *
     * <p>动作在创建句柄时立即开始，结果被缓存；{@link IdempotentTask} 的多个回调与
     * {@link IdempotentTask#mono()} 多次订阅都只对应一次执行。</p>
     *
     * @param key    业务幂等键
     * @param action 待执行动作
     * @param <T>    返回值类型
     * @return 异步任务句柄
     */
    public <T> IdempotentTask<T> executeAsync(String key, IdempotentAction<T> action) {
        return executeAsync(key, IdempotentOptions.defaults(), action);
    }

    /**
     * 异步执行（带选项）。
     *
     * <p>阻塞动作在 Reactor 的 {@code boundedElastic} 调度上执行，不占用调用线程；
     * 语义与 {@link #executeResult(String, IdempotentOptions, Supplier)} 完全一致（含事后超时判定、
     * 失败重试与重复返回）。未收口的 {@link Error}（{@code captureErrors=false}）以错误信号结束，
     * 由 {@link IdempotentTask#onError(Consumer)} 接收。</p>
     *
     * @param key     业务幂等键
     * @param options 执行选项，null 走默认选项
     * @param action  待执行动作
     * @param <T>     返回值类型
     * @return 异步任务句柄
     */
    public <T> IdempotentTask<T> executeAsync(String key, IdempotentOptions options, IdempotentAction<T> action) {
        IdempotentOptions opts = options == null ? IdempotentOptions.defaults() : options;
        AtomicBoolean cancelled = new AtomicBoolean();
        CompletableFuture<IdempotentResult<T>> future = new CompletableFuture<>();
        IdempotentTask<T> task = new IdempotentTask<>(future, cancelled);
        Disposable handle = Schedulers.boundedElastic().schedule(() -> {
            try {
                future.complete(executeResult(key, opts, () -> {
                    if (cancelled.get()) {
                        throw new IllegalStateException("幂等任务已取消");
                    }
                    return action.execute();
                }));
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        });
        task.attach(handle);
        return task;
    }

    /**
     * 是否还能再试一次：必须开启释放抢占，否则状态仍在、重新抢占必然失败。
     */
    private static boolean canRetry(IdempotentOptions opts, int attempt) {
        return opts.releaseOnFailure() && attempt < opts.attempts();
    }

    /**
     * 退避等待。
     *
     * @return 正常等待返回 true；被中断返回 false（由调用方恢复中断标记）
     */
    private static boolean awaitBackoff(IdempotentOptions opts) {
        Duration backoff = opts.retryBackoff();
        if (backoff == null || backoff.isZero()) {
            return true;
        }
        try {
            Thread.sleep(backoff.toMillis());
            return true;
        } catch (InterruptedException ignored) {
            return false;
        }
    }

    private static Duration elapsedSince(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos);
    }

    /**
     * 原样重新抛出：Error 与运行时异常保持类型，受检异常包成运行时异常。
     */
    private static RuntimeException rethrow(Throwable error) {
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error instanceof Error fatal) {
            throw fatal;
        }
        throw new IllegalStateException(error);
    }

    /**
     * 判断幂等键是否已处理完成。
     *
     * @param key 业务幂等键
     * @return 已完成返回 true
     */
    public boolean isProcessed(String key) {
        return (provider != null ? provider : resolve("default")).isProcessed(name + ":" + key);
    }

    /** 场景名称。 */
    public String name() {
        return name;
    }

    /**
     * 解析提供者：优先 SPI，未找到回落默认实现。
     *
     * @param type 提供者类型
     * @return 提供者实例
     */
    private static IdempotentProvider resolve(String type) {
        String name = type == null || type.isBlank() ? "default" : type.trim();
        try {
            IdempotentProvider found = ServiceProvider.of(IdempotentProvider.class).getExtension(name);
            if (found != null) {
                return found;
            }
        } catch (Exception ignored) {
        }
        return DefaultIdempotentProvider.of(name);
    }
}
