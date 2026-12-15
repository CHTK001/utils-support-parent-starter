package com.chua.common.support.concurrent.threadflow;

/**
 * 线程 CPU 亲和绑定 SPI。
 *
 * <p>定义「把当前线程绑定到指定 CPU 集合」的系统调用契约：实现方负责
 * {@code sched_setaffinity}（Linux）/ {@code SetThreadAffinityMask}（Windows）
 * 等原生调用，上层（{@link ThreadFlow} 的线程工厂 / 任务包装）只负责在任务开始前
 * 调用 {@link #bindCurrent(int[])}、结束时调用 {@link #unbindCurrent()} 恢复原掩码。</p>
 *
 * <p>本接口只在「线程帧内」调用：{@link #bindCurrent(int[])} 以当前调用线程为对象，
 * 因此不需要传 {@code Thread} 引用，绑核与解绑都在同一个线程上成对出现。
 * 平台线程之外的虚拟线程禁止调用本接口（虚拟线程不独占载体线程，绑核无意义）。</p>
 *
 * <p>契约实现在独立模块 {@code utils-support-affinity-starter}（extra-parent，OpenHFT affinity/JNA），
 * 别名 {@code openhft}；未引入该模块时 {@code ServiceProvider} 取不到实现，
 * {@link ThreadFlow} 按「不绑核」降级，任务照常执行，不抛错、不打断。</p>
 *
 * <p>失败语义：实现方在系统调用失败（权限不足、CPU 编号越界、平台不支持）时
 * 应记录日志并返回 {@code false}，不得抛出未捕获异常打断任务；调用方据返回值
 * 决定是否继续执行（{@code false} 时仍照常运行任务，只是无亲和效果）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ThreadAffinityProvider {

    /**
     * 能力是否可用：平台支持且原生库已就绪。
     *
     * <p>实现方可以在这里触发一次惰性探测；调用方不应假设本方法无副作用。</p>
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 把当前线程绑定到给定的逻辑 CPU 集合。
     *
     * @param cpus 逻辑 CPU 编号数组（从 0 开始）；空数组时直接返回 {@code false}
     * @return 绑定成功返回 {@code true}
     */
    boolean bindCurrent(int[] cpus);

    /**
     * 解除当前线程的绑定，恢复调用前的掩码。
     *
     * <p>从未调用 {@link #bindCurrent(int[])}（或绑核失败）时直接返回 {@code false}，
     * 不做任何系统调用。</p>
     *
     * @return 解绑成功返回 {@code true}
     */
    boolean unbindCurrent();
}
