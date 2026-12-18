package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;

import java.nio.charset.StandardCharsets;

/**
 * 被改写字节码调用的字符串常量解密入口。
 *
 * <p>打包时字符串常量按 {@code nonce||cipher||tag} 加密并 Base64 编码后写回常量池，
 * 运行时由本类还原。密钥只在引导阶段安装一次。</p>
 */
public final class ShieldStrings {

    private static final byte[] AAD = CryptoSupport.ascii("strings");
    private static volatile byte[] key;

    private ShieldStrings() {
    }

    public static void install(byte[] stringKey) {
        key = stringKey.clone();
    }

    public static String reveal(String encoded) {
        byte[] current = key;
        if (current == null) {
            throw new ShieldException("字符串常量密钥未安装（string key not installed）");
        }
        byte[] plain = AesGcm.open(current, CryptoSupport.unbase64(encoded), AAD);
        try {
            return new String(plain, StandardCharsets.UTF_8);
        } finally {
            CryptoSupport.zeroize(plain);
        }
    }

    public static void clear() {
        byte[] current = key;
        key = null;
        CryptoSupport.zeroize(current);
    }
}
