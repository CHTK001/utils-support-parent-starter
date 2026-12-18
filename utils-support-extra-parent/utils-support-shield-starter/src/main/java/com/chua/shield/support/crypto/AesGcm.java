package com.chua.shield.support.crypto;

import com.chua.shield.support.ShieldException;

import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM 加解密，密文布局为 {@code 12 字节随机 nonce || 密文 || 16 字节 tag}。
 *
 * <p>每次加密都会生成独立 nonce；AAD 绑定条目身份（类名/资源名/标签），
 * 因此把 A 条目的密文换到 B 条目会直接认证失败。</p>
 */
public final class AesGcm {

    /** GCM 推荐 96 位 nonce。 */
    public static final int NONCE_BYTES = 12;

    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private AesGcm() {
    }

    public static byte[] seal(byte[] key, byte[] plaintext, byte[] aad) {
        byte[] nonce = CryptoSupport.random(NONCE_BYTES);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(checkKey(key), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            byte[] sealed = cipher.doFinal(plaintext);
            return CryptoSupport.concat(nonce, sealed);
        } catch (GeneralSecurityException e) {
            throw new ShieldException("AES-GCM 加密失败", e);
        }
    }

    public static byte[] open(byte[] key, byte[] sealed, byte[] aad) {
        if (sealed == null || sealed.length <= NONCE_BYTES) {
            throw new ShieldException("密文格式非法（cipher text too short）");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        byte[] body = new byte[sealed.length - NONCE_BYTES];
        System.arraycopy(sealed, 0, nonce, 0, NONCE_BYTES);
        System.arraycopy(sealed, NONCE_BYTES, body, 0, body.length);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(checkKey(key), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new ShieldException("解密失败：密钥或文件已被篡改（decrypt failed）", e);
        } finally {
            CryptoSupport.zeroize(body);
        }
    }

    private static byte[] checkKey(byte[] key) {
        if (key == null || (key.length != 16 && key.length != 24 && key.length != 32)) {
            throw new ShieldException("AES 密钥长度非法");
        }
        return key;
    }
}
