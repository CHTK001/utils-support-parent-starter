package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseCodec;
import com.chua.shield.support.license.LicensePayload;
import com.chua.shield.support.machine.MachineFingerprint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 启动守卫：校验清单与许可证、比对机器指纹，并按清单选择密钥提供者。
 *
 * <p>默认 {@code java} 提供者把主密钥解在 JVM 堆内；{@code native} 提供者把主密钥交给
 * {@code shield-keyholder} 原生进程持有，JVM 只转发密文。校验失败一律抛 {@link ShieldException}。</p>
 */
public final class ShieldGuard implements AutoCloseable {

    private final ShieldKeyProvider provider;
    private final String binding;
    private final String appId;
    private boolean closed;

    private ShieldGuard(ShieldKeyProvider provider, String binding, String appId) {
        this.provider = provider;
        this.binding = binding;
        this.appId = appId;
    }

    /**
     * 用本机指纹打开受保护 jar。
     */
    public static ShieldGuard open(Path jar) {
        return open(jar, MachineFingerprint.label());
    }

    /**
     * 指定指纹标签打开（测试与探针用）。
     */
    public static ShieldGuard open(Path jar, String bindingLabel) {
        String appId;
        String format;
        String providerName;
        String keyHelper;
        byte[] licenseToken;
        byte[] keyBox;
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Manifest manifest = jarFile.getManifest();
            if (manifest == null) {
                throw new ShieldException("受保护程序缺少 MANIFEST（manifest is missing）");
            }
            Attributes attributes = manifest.getMainAttributes();
            format = attributes.getValue(ShieldFormat.ATTR_FORMAT);
            appId = attributes.getValue(ShieldFormat.ATTR_APP_ID);
            providerName = attributes.getValue(ShieldFormat.ATTR_KEY_PROVIDER);
            keyHelper = attributes.getValue(ShieldFormat.ATTR_KEY_HELPER);
            if (!ShieldFormat.VERSION.equals(format)) {
                throw new ShieldException("保护格式不支持（shield format=" + format + "）");
            }
            licenseToken = ShieldFormat.requireEntry(jarFile, ShieldFormat.LICENSE_ENTRY);
            keyBox = ShieldFormat.requireEntry(jarFile, ShieldFormat.KEY_ENTRY);
        } catch (IOException e) {
            throw new ShieldException("读取受保护程序失败：" + jar, e);
        }

        LicenseCodec.Verified verified = LicenseCodec.verify(licenseToken);
        LicensePayload payload = verified.payload();
        if (appId == null || !appId.equals(payload.appId())) {
            throw new ShieldException("许可证不属于本程序（appId mismatch）");
        }
        if (payload.expired(System.currentTimeMillis())) {
            throw new ShieldException("许可证已过期（license expired）");
        }
        if (!payload.accepts(bindingLabel)) {
            throw new ShieldException("机器指纹不匹配（machine fingerprint mismatch）：当前=" + bindingLabel);
        }
        String effectiveBinding = payload.bindings().contains(MachineFingerprint.PORTABLE)
                ? MachineFingerprint.PORTABLE
                : bindingLabel;
        String name = providerName == null || providerName.isBlank() ? "java" : providerName.trim();
        byte[] digest = CryptoSupport.sha256(verified.payloadBytes());
        ShieldKeyProvider provider = switch (name) {
            case "java" -> new JavaKeyProvider(keyBox, effectiveBinding, digest, verified.signature());
            case "native" -> new NativeKeyProvider(resolveHelper(jar, keyHelper),
                    keyBox, licenseToken, effectiveBinding);
            default -> throw new ShieldException("未知密钥提供者：" + name);
        };
        return new ShieldGuard(provider, effectiveBinding, appId);
    }

    private static Path resolveHelper(Path jar, String manifestHelper) {
        String override = System.getProperty("shield.keyhelper");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim());
        }
        String helper = manifestHelper == null || manifestHelper.isBlank()
                ? ShieldFormat.DEFAULT_KEY_HELPER
                : manifestHelper.trim();
        Path path = Path.of(helper);
        if (path.isAbsolute()) {
            return path;
        }
        Path jarDir = jar.toAbsolutePath().getParent();
        Path beside = jarDir == null ? path : jarDir.resolve(helper);
        if (Files.isRegularFile(beside)) {
            return beside;
        }
        // 不在 jar 同目录时，从 jar 的 META-INF/shield/helper/ 释放到临时目录
        return extractHelper(jar, helper);
    }

    private static Path extractHelper(Path jar, String helperFileName) {
        String hash = CryptoSupport.hex(CryptoSupport.sha256(
                CryptoSupport.ascii(jar.toAbsolutePath().toString()))).substring(0, 16);
        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "chua-shield-helper-" + hash);
        try {
            Files.createDirectories(dir);
            try (JarFile jarFile = new JarFile(jar.toFile())) {
                String prefix = "META-INF/shield/helper/";
                boolean found = false;
                var entries = jarFile.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
                        continue;
                    }
                    String fileName = entry.getName().substring(prefix.length());
                    if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\")) {
                        continue;
                    }
                    Path target = dir.resolve(fileName);
                    if (!Files.exists(target)) {
                        try (var in = jarFile.getInputStream(entry)) {
                            Files.copy(in, target);
                        }
                    }
                    if (fileName.equals(helperFileName)) {
                        found = true;
                    }
                }
                if (!found) {
                    throw new ShieldException("原生密钥进程不在 jar 同目录，且 jar 内未携带：" + helperFileName);
                }
            }
            return dir.resolve(helperFileName);
        } catch (IOException e) {
            throw new ShieldException("释放原生密钥进程失败：" + helperFileName, e);
        }
    }

    /**
     * 解密一个条目。
     */
    public byte[] decrypt(String label, byte[] sealed) {
        checkOpen();
        return provider.decrypt(label, sealed);
    }

    public ShieldKeyProvider provider() {
        checkOpen();
        return provider;
    }

    public String binding() {
        return binding;
    }

    public String appId() {
        return appId;
    }

    private void checkOpen() {
        if (closed) {
            throw new ShieldException("保护上下文已关闭（guard is closed）");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            provider.close();
        }
    }
}
