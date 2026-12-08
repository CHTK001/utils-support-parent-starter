package com.chua.common.support.nativeapi;

/**
 * 网络测速原生桥 SPI。
 *
 * <p>由 {@code utils-support-native-iperf} 提供实现（libiperf 动态库 + JNA）。
 * 契约层只出现平台无关的记录与枚举，iperf 的句柄、JNA 类型全部收敛在实现模块内。</p>
 *
 * <p>调用方通常不直接持有本接口，而是经 {@link NativeServices#get(Class)}
 * 查找；制品缺失时返回 {@code null}，业务侧按能力不可用降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SpeedTestProvider extends NativeService {

    /**
     * 实现的原生库版本（用于诊断与能力声明）。
     *
     * @return 版本字符串；不可用时允许返回 {@code null}
     */
    String version();

    /**
     * 对一批目标发起测速。
     *
     * <p>{@link SpeedTestRequest#mode()} 决定回传内容：</p>
     * <ul>
     *   <li>{@link SpeedTestMode#PER_IP}：返回每个目标的明细；</li>
     *   <li>{@link SpeedTestMode#TOTAL}：返回汇总（合计吞吐、成功率与均值）。</li>
     * </ul>
     *
     * @param request 测速请求
     * @return 测速报告；请求为空或无可用目标时各集合为空、汇总计数为 0
     */
    SpeedTestReport measure(SpeedTestRequest request);
}