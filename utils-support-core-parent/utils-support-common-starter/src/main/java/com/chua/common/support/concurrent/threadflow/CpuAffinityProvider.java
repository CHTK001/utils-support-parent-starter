package com.chua.common.support.concurrent.threadflow;

/**
 * CPU 亲和（CPU affinity）配置 SPI。
 *
 * <p>定义「把线程绑定到哪几颗 CPU」这一策略的解析契约：实现方根据自身配置
 * 给出逻辑 CPU 编号集合，供 {@link ThreadFlow} 在创建线程 / 线程池时消费。</p>
 *
 * <p>本接口只回答「绑哪些核」，不回答「如何调系统调用」——后者由
 * {@link ThreadAffinityProvider} 承担，两者通过 {@code ServiceProvider} 分开取用，
 * 宿主按需装配任一层，没有实现时统一降级为不绑核，不影响任务执行。</p>
 *
 * <p>默认实现 {@link SystemPropertyCpuAffinityProvider}（别名 {@code sysprop}）
 * 读取系统属性 {@value #PROPERTY_NAME}，格式为逗号分隔的逻辑 CPU 编号，
 * 例如 {@code -Dchua.threadflow.cpus=0,2,4}；未配置或格式非法时返回空集，
 * 表示不绑核。</p>
 *
 * <p>逻辑 CPU 编号是单机维度的序号（从 0 开始），不是物理核号；宿主替换为
 * 环境变量 / 配置文件实现时，只需新增 {@code @Spi} 实现并在
 * {@code META-INF/extensions} 索引登记，{@link ThreadFlow} 无需改动。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface CpuAffinityProvider {

    /**
     * 系统属性键（逗号分隔的逻辑 CPU 编号列表）。
     */
    String PROPERTY_NAME = "chua.threadflow.cpus";

    /**
     * 解析当前配置命中的逻辑 CPU 编号集合。
     *
     * <p>返回空数组表示「不绑核」（走默认调度）。实现方不得返回 {@code null}；
     * 编号必须去重、升序，且不得包含负数（负数视为未配置而剔除）。</p>
     *
     * @return 逻辑 CPU 编号数组，空数组表示不绑核
     */
    int[] cpus();

    /**
     * 本实现是否已提供有效配置（非空 CPU 集合）。
     *
     * @return 有有效绑核配置返回 {@code true}
     */
    default boolean configured() {
        return cpus().length > 0;
    }
}
