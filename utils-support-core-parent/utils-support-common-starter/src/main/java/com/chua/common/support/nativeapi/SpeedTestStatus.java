package com.chua.common.support.nativeapi;

/**
 * 单个目标的测速状态。
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum SpeedTestStatus {

    /**
     * 测量成功。
     */
    SUCCESS,
    /**
     * 测量失败（连接失败、超时等），原因见 {@link SpeedTestResult#error()}。
     */
    FAILED,
    /**
     * 能力不可用（native 制品缺失或实现声明不可用）。
     */
    UNSUPPORTED
}