package com.chua.shield.support.crypto;

import com.chua.shield.support.ShieldException;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * 主密钥信封：把 32 字节主密钥用「指纹 + 许可证」派生的包裹密钥加密后写入
 * {@code META-INF/shield/key.bin}。
 *
 * <p>换机器、改许可证载荷、改签名或改盐，都无法重新得到同一把包裹密钥，
 * 因此离线状态下主密钥不可用，受保护类也就无法解密。</p>
 *
 * <pre>
 * "CSK1" | 盐(16) | AES-GCM 密文（nonce||ct||tag）
 * </pre>
 */
public final class ShieldKeyBox {

    private static final byte[] MAGIC = CryptoSupport.ascii("CSK1");
    private static final int SALT_BYTES = 16;
    private static final byte[] AAD = CryptoSupport.ascii("chua-shield/keybox");

    private ShieldKeyBox() {
    }

    /**
     * 包裹主密钥。
     *
     * @param master        32 字节主密钥
     * @param bindingLabel  目标机器指纹标签，或 {@code portable}
     * @param licenseDigest 许可证载荷的 SHA-256
     * @param signature     许可证 Ed25519 签名
     */
    public static byte[] seal(byte[] master, String bindingLabel, byte[] licenseDigest, byte[] signature) {
        byte[] salt = CryptoSupport.random(SALT_BYTES);
        byte[] key = KeyDerivation.wrappingKey(salt, bindingLabel, licenseDigest, signature);
        try {
            byte[] sealed = AesGcm.seal(key, master, AAD);
            return CryptoSupport.concat(MAGIC, salt, sealed);
        } finally {
            CryptoSupport.zeroize(key);
        }
    }

    /**
     * 解开主密钥；绑定不匹配或文件被改动时抛 {@link ShieldException}。
     */
    public static byte[] open(byte[] box, String bindingLabel, byte[] licenseDigest, byte[] signature) {
        if (box == null || box.length <= MAGIC.length + SALT_BYTES) {
            throw new ShieldException("主密钥文件损坏（key box is invalid）");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(box))) {
            byte[] magic = in.readNBytes(MAGIC.length);
            if (!CryptoSupport.constantTimeEquals(magic, MAGIC)) {
                throw new ShieldException("主密钥文件格式非法（key box magic mismatch）");
            }
            byte[] salt = in.readNBytes(SALT_BYTES);
            byte[] sealed = in.readAllBytes();
            byte[] key = KeyDerivation.wrappingKey(salt, bindingLabel, licenseDigest, signature);
            try {
                return AesGcm.open(key, sealed, AAD);
            } finally {
                CryptoSupport.zeroize(key);
                CryptoSupport.zeroize(salt);
            }
        } catch (IOException e) {
            throw new ShieldException("主密钥文件损坏（key box read failed）", e);
        }
    }

    /**
     * 判断一段字节是否是主密钥信封（用于 inspect / 诊断）。
     */
    public static boolean isKeyBox(byte[] data) {
        return data != null && data.length > MAGIC.length
                && Arrays.equals(Arrays.copyOf(data, MAGIC.length), MAGIC);
    }
}
