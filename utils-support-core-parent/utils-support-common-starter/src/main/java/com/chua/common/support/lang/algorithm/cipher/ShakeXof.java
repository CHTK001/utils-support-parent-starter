package com.chua.common.support.lang.algorithm.cipher;

/**
 * SHAKE128/SHAKE256 可扩展输出的原生实现（FIPS 202，Keccak-f[1600]）。
 *
 * <p>JDK {@code MessageDigest} 的 SHAKE 只有固定输出长度（128→32、256→64 字节）
 * 且没有长度设置 API，Ed448 钳制所需的 114 字节与 {@code DigestUtils} 的任意长度
 * 输出都够不到。本类按 FIPS 202 用纯 Java Keccak-f1600 实现 sponge 吸收/挤出：
 * SHAKE128 速率 168 字节、SHAKE256 速率 136 字节，分隔后缀 {@code 1111}（0x1F）。
 * 仅供本包与 {@code DigestUtils} 的任意长度输出使用，不依赖 BouncyCastle。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ShakeXof {

    private static final long[] ROUND_CONSTANTS = {
            0x0000000000000001L, 0x0000000000008082L, 0x800000000000808AL, 0x8000000080008000L,
            0x000000000000808BL, 0x0000000080000001L, 0x8000000080008081L, 0x8000000000008009L,
            0x000000000000008AL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000AL,
            0x000000008000808BL, 0x800000000000008BL, 0x8000000000008089L, 0x8000000000008003L,
            0x8000000000008002L, 0x8000000000000080L, 0x000000000000800AL, 0x800000008000000AL,
            0x8000000080008081L, 0x8000000000008080L, 0x0000000080000001L, 0x8000000080008008L
    };

    private static final int[] ROTATION_OFFSETS = {
            0, 1, 62, 28, 27,
            36, 44, 6, 55, 20,
            3, 10, 43, 25, 39,
            41, 45, 15, 21, 8,
            18, 2, 61, 56, 14
    };

    private static final int[] PI_POSITIONS = {
            10, 7, 11, 17, 18,
            3, 5, 16, 8, 21,
            24, 4, 15, 23, 19,
            13, 12, 2, 20, 14,
            22, 9, 6, 1
    };

    private ShakeXof() {
    }

    /**
     * SHAKE256 扩展输出（Ed448 钳制专用，速率 136 字节）。
     *
     * @param data         输入字节
     * @param outputLength 输出字节数，必须为正数
     * @return 扩展输出
     */
    static byte[] shake256(byte[] data, int outputLength) {
        return shake(data, 256, outputLength);
    }

    /**
     * SHAKE 扩展输出（128→168 字节速率，256→136 字节速率）。
     *
     * @param data         输入字节，不得为 null
     * @param bits         128 或 256
     * @param outputLength 输出字节数，必须为正数
     * @return 扩展输出
     */
    static byte[] shake(byte[] data, int bits, int outputLength) {
        if (data == null) {
            throw new IllegalArgumentException("SHAKE 输入不能为空");
        }
        if (bits != 128 && bits != 256) {
            throw new IllegalArgumentException("SHAKE 位数只支持 128/256");
        }
        if (outputLength <= 0) {
            throw new IllegalArgumentException("SHAKE 输出长度必须为正数");
        }
        int rate = bits == 128 ? 168 : 136;
        long[] state = new long[25];
        int offset = 0;
        while (offset + rate <= data.length) {
            absorbBlock(state, data, offset, rate);
            keccakF(state);
            offset += rate;
        }
        int remaining = data.length - offset;
        byte[] block = new byte[rate];
        System.arraycopy(data, offset, block, 0, remaining);
        block[remaining] = 0x1F;
        block[rate - 1] |= (byte) 0x80;
        absorbBlock(state, block, 0, rate);
        keccakF(state);
        byte[] out = new byte[outputLength];
        int produced = 0;
        while (produced < outputLength) {
            int take = Math.min(rate, outputLength - produced);
            squeezeBlock(state, out, produced, take);
            produced += take;
            if (produced < outputLength) {
                keccakF(state);
            }
        }
        return out;
    }

    private static void absorbBlock(long[] state, byte[] data, int offset, int length) {
        for (int i = 0; i < length; i++) {
            int lane = i / 8;
            int shift = (i % 8) * 8;
            state[lane] ^= ((long) (data[offset + i] & 0xFF)) << shift;
        }
    }

    private static void squeezeBlock(long[] state, byte[] out, int offset, int length) {
        for (int i = 0; i < length; i++) {
            int lane = i / 8;
            int shift = (i % 8) * 8;
            out[offset + i] = (byte) ((state[lane] >>> shift) & 0xFF);
        }
    }

    private static void keccakF(long[] state) {
        long[] bc = new long[5];
        for (int round = 0; round < 24; round++) {
            for (int x = 0; x < 5; x++) {
                bc[x] = state[x] ^ state[x + 5] ^ state[x + 10] ^ state[x + 15] ^ state[x + 20];
            }
            for (int x = 0; x < 5; x++) {
                long t = bc[(x + 4) % 5] ^ rotateLeft(bc[(x + 1) % 5], 1);
                for (int y = 0; y < 25; y += 5) {
                    state[y + x] ^= t;
                }
            }
            long t = state[1];
            for (int i = 0; i < 24; i++) {
                int j = PI_POSITIONS[i];
                long tmp = state[j];
                state[j] = rotateLeft(t, ROTATION_OFFSETS[i]);
                t = tmp;
            }
            for (int y = 0; y < 25; y += 5) {
                for (int x = 0; x < 5; x++) {
                    bc[x] = state[y + x];
                }
                for (int x = 0; x < 5; x++) {
                    state[y + x] ^= (~bc[(x + 1) % 5]) & bc[(x + 2) % 5];
                }
            }
            state[0] ^= ROUND_CONSTANTS[round];
        }
    }

    private static long rotateLeft(long value, int shift) {
        return shift == 0 ? value : (value << shift) | (value >>> (64 - shift));
    }
}
