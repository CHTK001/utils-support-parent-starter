package com.chua.common.support.nativeapi;

/**
 * 测速结果输出模式。
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum SpeedTestMode {

    /**
     * 逐目标明细：返回每个目标的吞吐、抖动与丢包。
     */
    PER_IP,
    /**
     * 总计汇总：返回合计吞吐、成功率与均值。
     */
    TOTAL
}