package com.chua.shield.support.license;

import com.chua.shield.support.ShieldException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Ed25519 签名的身份文件：一次生成，私钥只留在发布方，公钥随许可证内嵌进 jar。
 *
 * <p>文件格式（UTF-8 文本）：</p>
 * <pre>
 * # chua-shield ed25519 key
 * private=&lt;PKCS#8 Base64&gt;
 * public=&lt;X.509 Base64&gt;
 * </pre>
 */
public final class LicenseKeyFiles {

    private static final String PRIVATE_PREFIX = "private=";
    private static final String PUBLIC_PREFIX = "public=";

    private LicenseKeyFiles() {
    }

    /**
     * 同时持有私钥与公钥；打包只需要私钥签名，公钥会被写进许可证。
     */
    public record Pair(PrivateKey privateKey, PublicKey publicKey) {
    }

    public static Pair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
            KeyPair pair = generator.generateKeyPair();
            return new Pair(pair.getPrivate(), pair.getPublic());
        } catch (GeneralSecurityException e) {
            throw new ShieldException("JDK 不支持 Ed25519（需要 JDK 15+）", e);
        }
    }

    public static void write(Path file, Pair pair) {
        String text = "# chua-shield ed25519 key\n"
                + PRIVATE_PREFIX + Base64.getEncoder().encodeToString(pair.privateKey().getEncoded()) + "\n"
                + PUBLIC_PREFIX + Base64.getEncoder().encodeToString(pair.publicKey().getEncoded()) + "\n";
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ShieldException("写入密钥文件失败：" + file, e);
        }
    }

    public static Pair read(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ShieldException("读取密钥文件失败：" + file, e);
        }
        String privateText = null;
        String publicText = null;
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(PRIVATE_PREFIX)) {
                privateText = trimmed.substring(PRIVATE_PREFIX.length()).trim();
            } else if (trimmed.startsWith(PUBLIC_PREFIX)) {
                publicText = trimmed.substring(PUBLIC_PREFIX.length()).trim();
            }
        }
        if (privateText == null || publicText == null) {
            throw new ShieldException("密钥文件格式非法：" + file);
        }
        try {
            KeyFactory factory = KeyFactory.getInstance("Ed25519");
            PrivateKey privateKey = factory.generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateText)));
            PublicKey publicKey = factory.generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(publicText)));
            return new Pair(privateKey, publicKey);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new ShieldException("密钥文件解析失败：" + file, e);
        }
    }
}
