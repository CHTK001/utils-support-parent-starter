package com.chua.common.support.concurrent.threadflow;

/**
 * 任务帧内 CPU 亲和钩子。
 *
 * <p>由 {@link ThreadFlow} 在平台执行器上注入，任务开始时调用 {@link #bind()}、
 * 结束（成功或异常）后配对调用 {@link #unbind()}。钩子实现负责解析当前生效的
 * CPU 集合并经 {@link ThreadAffinityProvider} SPI 落到系统调用；
 * SPI 无实现 / 未配置 / 系统调用失败时 {@link #bind()} 返回 {@code false}，
 * 任务照常执行，不抛错。</p>
 *
 * <p>虚拟线程、响应式与同步执行器不注入本钩子（虚拟线程无固定载体线程，
 * 绑核无意义；同步执行在调用线程，私自改调用者掩码不安全）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface AffinityHook {

    /**
     * 任务开始时在当前线程绑核。
     *
     * @return 已真正绑核返回 {@code true}（此时必须配对 {@link #unbind()}）
     */
    boolean bind();

    /**
     * 任务结束时解绑，恢复调用前的掩码。
     */
    void unbind();
}
