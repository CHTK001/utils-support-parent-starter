package com.chua.common.support.ai.chat;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按成员的并发准入（AND 条件之一）。
 *
 * <p>与「供应商级并发」（{@code AccountChannelConcurrencyService}）叠加使用：供应商级约束
 * 整个渠道，成员级只约束一个 API Key。名额为 0 视为「不限制」，任何正数都会让该成员在
 * 取不到名额时等待 {@link ConcurrentChatClient} 同款准入语义。</p>
 *
 * <p>状态只在进程内有效；调低上限不替换 in-flight 计数，只影响新请求。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public final class MemberConcurrency {

    /** 1 = 不限；>1 = 该成员同时允许的调用数。 */
    private final int limit;
    /** 当前已取得名额的调用数。 */
    private final AtomicInteger active = new AtomicInteger();

    private MemberConcurrency(int limit) {
        this.limit = limit;
    }

    /**
     * 创建成员并发状态。
     *
     * @param limit 上限（<=0 视为不限）
     * @return 状态
     */
    public static MemberConcurrency of(int limit) {
        return new MemberConcurrency(limit);
    }

    /**
     * 当前生效上限。
     *
     * @return 上限；0 表示不限
     */
    public int limit() {
        return limit;
    }

    /**
     * 当前在途调用数。
     *
     * @return 活跃数
     */
    public int active() {
        return active.get();
    }

    /**
     * 是否允许再发起一个调用（限额未满或未配置上限）。
     *
     * @return true 表示可放行
     */
    public boolean tryAcquire() {
        if (limit <= 0) {
            return true;
        }
        while (true) {
            int current = active.get();
            if (current >= limit) {
                return false;
            }
            if (active.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /**
     * 归还一个名额（幂等：低于 0 不会出现）。
     */
    public void release() {
        active.updateAndGet(v -> Math.max(0, v - 1));
    }

    /**
     * 在成员并发额度内执行一段调用，结束时自动归还。
     *
     * @param task 调用
     * @param <T>  返回类型
     * @return task 返回值
     * @throws Exception task 抛出的异常
     */
    public <T> T run(Callable<T> task) throws Exception {
        if (!tryAcquire()) {
            throw new MemberCapacityException(limit);
        }
        try {
            return task.call();
        } finally {
            release();
        }
    }

    /**
     * 快照（日志与排障用）。
     *
     * @return active/limit 文本
     */
    public String snapshot() {
        return active.get() + "/" + limit;
    }
}
