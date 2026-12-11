package com.chua.common.support.nativeapi;

import java.util.Objects;

/**
 * 单个目标的测速结果。
 *
 * @param ip             目标 IP
 * @param port           目标端口
 * @param label          展示名
 * @param category       来源分类
 * @param bitsPerSecond  吞吐量（bit/s）；失败或无数据为 0
 * @param jitterMillis   抖动（毫秒）；未测得为 {@code NaN}
 * @param lossPercent    丢包率（%）；无丢包为 0
 * @param status         结果状态
 * @param error          失败原因；成功为 {@code null}
 * @author CH
 * @since 4.0.0.51
 */
public record SpeedTestResult(String ip,
                             int port,
                             String label,
                             String category,
                             long bitsPerSecond,
                             double jitterMillis,
                             double lossPercent,
                             SpeedTestStatus status,
                             String error) {

    /**
     * 构造一条失败结果（供实现方与业务层统一使用）。
     *
     * @param ip       目标 IP
     * @param port     目标端口
     * @param label    展示名
     * @param category 来源分类
     * @param error    失败原因
     * @return 失败结果
     */
    public static SpeedTestResult failed(String ip, int port, String label, String category, String error) {
        return new SpeedTestResult(ip, port, label, category, 0L, Double.NaN, 0.0,
                SpeedTestStatus.FAILED, error);
    }

    /**
     * 紧凑构造器：必填与数值域合法性。
     */
    public SpeedTestResult {
        Objects.requireNonNull(ip, "ip 不能为空");
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("端口非法: " + port);
        }
        if (status == null) {
            throw new IllegalArgumentException("status 不能为空");
        }
        if (bitsPerSecond < 0 || lossPercent < 0 || lossPercent > 100) {
            throw new IllegalArgumentException("数值域非法");
        }
        if ((status == SpeedTestStatus.SUCCESS) != (error == null)) {
            throw new IllegalArgumentException("status 与 error 必须一致");
        }
    }
}