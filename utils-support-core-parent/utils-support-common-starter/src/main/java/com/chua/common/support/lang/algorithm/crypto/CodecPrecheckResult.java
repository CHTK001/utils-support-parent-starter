// A20/A30/A31: 状态枚举与字段属契约形状本身，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

/**
 * 预检结论（{@link CodecPrecheck#check(String, String)} 的返回值）。
 *
 * <p>预检只回答问题，不抛异常：宿主启动期调用后按 {@link #status()} 决定是否放行启动；
 * {@link #errorCode()} 在失败时给出稳定错误码，供宿主映射文案与日志检索。</p>
 *
 * @param type             实际校验的规范类型名（小写）
 * @param status           结论状态
 * @param errorCode        失败时的稳定错误码（成功时为 null）
 * @param detail           可读细节（成功时简述往返口径，失败时给出补救指引）
 * @param capability       该算法的能力行（未知类型时为 null）
 * @param checkedAtMillis  预检完成时的毫秒时间戳
 */
public record CodecPrecheckResult(
        String type,
        Status status,
        CodecErrorCode errorCode,
        String detail,
        CodecCapability capability,
        long checkedAtMillis) {

    /**
     * 预检结论状态。
     */
    public enum Status {
        /**
         * 构建 + 往返（或密钥形状）校验全部通过。
         */
        OK,
        /**
         * 类型未登记。
         */
        UNKNOWN_TYPE,
        /**
         * 依赖的可选提供者不在类路径（如 SM4 缺 bc）。
         */
        PROVIDER_MISSING,
        /**
         * 密钥缺失/非法/指纹不匹配/生产门禁未满足等绑定期失败。
         */
        INVALID_KEY,
        /**
         * 构建成功但往返校验失败（实现本身不可用）。
         */
        ROUNDTRIP_FAILED
    }

    /**
     * 是否可用（{@link Status#OK} 才为 true）。
     *
     * @return 可用返回 true
     */
    public boolean available() {
        return status == Status.OK;
    }
}
