package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;

import java.nio.charset.StandardCharsets;

/**
 * 被改写字节码调用的字符串常量解密入口。
 *
 * <p>打包时字符串常量按 {@code nonce||cipher||tag} 加密并 Base64 编码后写回常量池，
 * 运行时由本类经当前密钥提供者还原；密钥不直接暴露给业务类。</p>
 */
public final class ShieldStrings {

    private static volatile ShieldKeyProvider provider;

    private ShieldStrings() {
    }

    public static void install(ShieldKeyProvider keyProvider) {
        provider = keyProvider;
    }

    public static String reveal(String encoded) {
        ShieldKeyProvider current = provider;
        if (current == null) {
            throw new ShieldException("字符串常量密钥未安装（string key not installed）");
        }
        byte[] plain = current.decrypt(ShieldFormat.STRING_LABEL, CryptoSupport.unbase64(encoded));
        try {
            return new String(plain, StandardCharsets.UTF_8);
        } finally {
            CryptoSupport.zeroize(plain);
        }
    }

    public static void clear() {
        provider = null;
    }
}
