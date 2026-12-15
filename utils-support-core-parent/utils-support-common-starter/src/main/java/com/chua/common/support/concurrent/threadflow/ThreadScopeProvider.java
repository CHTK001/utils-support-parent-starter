package com.chua.common.support.concurrent.threadflow;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;

/**
 * 线程作用域提供者 SPI：按运行时版本决定用 JDK 内置还是自研作用域实现。
 *
 * <p>本接口只回答「当前运行时该用哪种作用域实现」，兼容 JDK 21 / 25 两种形态：
 * JDK 25 已内置 {@code java.util.concurrent.StructuredTaskScope}（Joiner 策略模型），
 * 低版本（21）只有预览版旧 API 或无内置作用域。</p>
 *
 * <ul>
 *   <li>别名 {@code jdk25}（{@link Jdk25ThreadScopeProvider}）：{@code Runtime.version().feature() >= 25}
 *       时可用，基于 JDK 内置 {@code StructuredTaskScope}；</li>
 *   <li>别名 {@code self}（{@link SelfThreadScopeProvider}）：任意版本可用，
 *       基于虚拟线程 + {@link java.util.concurrent.Future} 的自研实现。</li>
 * </ul>
 *
 * <p>取用口径：{@code ServiceProvider.of(ThreadScopeProvider.class)} 按优先级取首个
 * {@link #available()} 为真的实现；显式指定时用别名直取（如 {@code getExtension("self")}）。
 * 本模块内两个实现同包，靠 {@code META-INF/extensions} 索引登记发现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ThreadScopeProvider {

    /**
     * 当前运行时是否可用（版本门槛 + 能力探测）。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 按给定执行器 / 工厂 / 策略打开一个作用域。
     *
     * @param name      作用域名称（用于线程命名与日志）
     * @param executor  子任务执行器，可为 {@code null}（按 {@code threadFactory} 建虚拟线程执行器）
     * @param factory   线程工厂，可为 {@code null}（默认命名工厂）
     * @param strategy  聚合策略，不可为 {@code null}（调用方保证）
     * @param threshold 策略阈值（用于 N_SUCCESS / N_FAIL）
     * @param listener  生命周期回调，可为 {@code null}
     * @return 已打开的作用域（调用方负责 {@code close()}）
     */
    ThreadScope open(String name, ExecutorService executor, ThreadFactory factory,
                     ThreadStrategy strategy, int threshold, ThreadFlowListener listener);
}
