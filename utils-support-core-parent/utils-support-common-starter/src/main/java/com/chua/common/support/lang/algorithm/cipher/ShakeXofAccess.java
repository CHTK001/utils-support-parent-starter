package com.chua.common.support.lang.algorithm.cipher;

/**
 * {@link ShakeXof} 的跨包访问桥（{@code ShakeXof} 为包私有实现，
 * 供同模块的 {@code DigestUtils} 取任意长度 SHAKE 输出）。
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ShakeXofAccess {

    private ShakeXofAccess() {
    }

    /**
     * SHAKE 扩展输出（128→168 字节速率，256→136 字节速率）。
     *
     * @param data         输入字节，不得为 null
     * @param bits         128 或 256
     * @param outputLength 输出字节数，必须为正数
     * @return 扩展输出
     */
    public static byte[] shake(byte[] data, int bits, int outputLength) {
        return ShakeXof.shake(data, bits, outputLength);
    }
}
