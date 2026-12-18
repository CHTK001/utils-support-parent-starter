package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;

/**
 * 数字常量解密入口：把 int/long 常量与包内随机密钥异或后编码成 Base64 令牌写回字节码，
 * 运行时由本类还原，避免数字常量以原值出现在 class 常量池/指令中。
 */
public final class ShieldNumbers {

    private static volatile int intMask;
    private static volatile long longMask;
    private static volatile boolean installed;

    private ShieldNumbers() {
    }

    public static void install(byte[] key) {
        if (key == null || key.length < 16) {
            throw new ShieldException("数字常量密钥长度非法");
        }
        intMask = ((key[0] & 0xFF) << 24) | ((key[1] & 0xFF) << 16)
                | ((key[2] & 0xFF) << 8) | (key[3] & 0xFF);
        long value = 0L;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (key[i] & 0xFFL);
        }
        longMask = value;
        installed = true;
    }

    public static int revealInt(String token) {
        if (!installed) {
            throw new ShieldException("数字常量密钥未安装（number key not installed）");
        }
        byte[] raw = CryptoSupport.unbase64(token);
        if (raw.length != 4) {
            throw new ShieldException("数字常量令牌非法");
        }
        int encoded = ((raw[0] & 0xFF) << 24) | ((raw[1] & 0xFF) << 16)
                | ((raw[2] & 0xFF) << 8) | (raw[3] & 0xFF);
        return encoded ^ intMask;
    }

    public static long revealLong(String token) {
        if (!installed) {
            throw new ShieldException("数字常量密钥未安装（number key not installed）");
        }
        byte[] raw = CryptoSupport.unbase64(token);
        if (raw.length != 8) {
            throw new ShieldException("长整型常量令牌非法");
        }
        long encoded = 0L;
        for (byte b : raw) {
            encoded = (encoded << 8) | (b & 0xFFL);
        }
        return encoded ^ longMask;
    }

    public static void clear() {
        installed = false;
        intMask = 0;
        longMask = 0L;
    }
}
