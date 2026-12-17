package com.chua.datasource.support.engine.cipher;

import com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher;

import java.util.Arrays;

/**
 * 测试用段加密实现（非安全，仅用于验证「算法可经 SPI 替换」）。
 *
 * <p>布局：{@code [0x7F][异或后的密文...]}，用作 {@code segmentCipher("test-xor")}；
 * 与默认 AES-GCM 完全不同的字节形态，能证明引擎真的换用了它而不是回落默认。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TestXorSegmentCipher implements SegmentCipher {

    /**
     * 魔数（用于区分本实现的密文）
     */
    private static final byte MAGIC = 0x7F;

    @Override
    public String name() {
        return "test-xor";
    }

    @Override
    public byte[] encrypt(byte[] plain, byte[] keyMaterial) {
        if (plain == null) {
            return null;
        }
        byte[] out = new byte[plain.length + 1];
        out[0] = MAGIC;
        byte k = keyMaterial != null && keyMaterial.length > 0 ? keyMaterial[0] : 0;
        for (int i = 0; i < plain.length; i++) {
            out[i + 1] = (byte) (plain[i] ^ k);
        }
        return out;
    }

    @Override
    public byte[] decrypt(byte[] sealed, byte[] keyMaterial) {
        if (sealed == null) {
            return null;
        }
        if (sealed.length < 1 || sealed[0] != MAGIC) {
            throw new IllegalStateException("不是 test-xor 的密文");
        }
        byte k = keyMaterial != null && keyMaterial.length > 0 ? keyMaterial[0] : 0;
        byte[] out = Arrays.copyOfRange(sealed, 1, sealed.length);
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (out[i] ^ k);
        }
        return out;
    }
}
