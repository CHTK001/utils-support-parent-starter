package com.chua.shield.support.license;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;

/**
 * 许可证签发与校验。
 *
 * <pre>
 * "CSL1" | int 公钥长度 | X.509 公钥 | int 签名长度 | Ed25519 签名 | 载荷
 * </pre>
 *
 * <p>签名只覆盖载荷；主密钥信封的包裹密钥还会把「载荷摘要 + 签名」一起作为派生输入，
 * 因此改载荷（换机器标签/续期）会让主密钥解不开，光换签名也解不开。</p>
 */
public final class LicenseCodec {

    private static final byte[] MAGIC = CryptoSupport.ascii("CSL1");
    private static final int MAX_KEY_BYTES = 256;
    private static final int ED25519_SIGNATURE_BYTES = 64;

    private LicenseCodec() {
    }

    /**
     * 签发结果；{@code token} 是写进 jar 的字节。
     */
    public record Issued(byte[] token, LicensePayload payload, byte[] payloadBytes, byte[] signature) {
    }

    /**
     * 校验结果。
     */
    public record Verified(LicensePayload payload, byte[] payloadBytes, byte[] signature, PublicKey publicKey) {
    }

    public static Issued issue(LicenseKeyFiles.Pair keys, LicensePayload payload) {
        byte[] payloadBytes = payload.encode();
        byte[] signature = sign(keys.privateKey(), payloadBytes);
        byte[] publicKey = keys.publicKey().getEncoded();
        try (ByteArrayOutputStream buffer = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(buffer)) {
            out.write(MAGIC);
            out.writeInt(publicKey.length);
            out.write(publicKey);
            out.writeInt(signature.length);
            out.write(signature);
            out.write(payloadBytes);
            out.flush();
            return new Issued(buffer.toByteArray(), payload, payloadBytes, signature);
        } catch (IOException e) {
            throw new IllegalStateException("许可证编码失败", e);
        }
    }

    public static Verified verify(byte[] token) {
        if (token == null || token.length < MAGIC.length + 8) {
            throw new ShieldException("许可证文件损坏（license token is invalid）");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(token))) {
            byte[] magic = in.readNBytes(MAGIC.length);
            if (!CryptoSupport.constantTimeEquals(magic, MAGIC)) {
                throw new ShieldException("许可证格式非法（license magic mismatch）");
            }
            int keyLength = in.readInt();
            if (keyLength <= 0 || keyLength > MAX_KEY_BYTES) {
                throw new ShieldException("许可证公钥长度非法（license key length）");
            }
            byte[] publicKeyBytes = in.readNBytes(keyLength);
            int signatureLength = in.readInt();
            if (signatureLength != ED25519_SIGNATURE_BYTES) {
                throw new ShieldException("许可证签名长度非法（license signature length）");
            }
            byte[] signature = in.readNBytes(signatureLength);
            byte[] payloadBytes = in.readAllBytes();
            PublicKey publicKey = KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(publicKeyBytes));
            if (!verify(publicKey, payloadBytes, signature)) {
                throw new ShieldException("许可证签名无效（license signature invalid）");
            }
            return new Verified(LicensePayload.decode(payloadBytes), payloadBytes, signature, publicKey);
        } catch (IOException e) {
            throw new ShieldException("许可证文件损坏（license token is corrupt）", e);
        } catch (GeneralSecurityException e) {
            throw new ShieldException("许可证公钥非法（license key is invalid）", e);
        }
    }

    private static byte[] sign(PrivateKey key, byte[] payload) {
        try {
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(key);
            signature.update(payload);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new ShieldException("许可证签名失败", e);
        }
    }

    private static boolean verify(PublicKey key, byte[] payload, byte[] signature) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(payload);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            throw new ShieldException("许可证校验失败", e);
        }
    }
}
