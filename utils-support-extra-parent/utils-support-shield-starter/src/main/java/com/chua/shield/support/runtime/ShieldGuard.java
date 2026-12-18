package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.crypto.KeyDerivation;
import com.chua.shield.support.crypto.ShieldKeyBox;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseCodec;
import com.chua.shield.support.license.LicensePayload;
import com.chua.shield.support.machine.MachineFingerprint;

import java.io.IOException;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 启动守卫：校验清单与许可证、比对机器指纹、解开主密钥。
 *
 * <p>全部校验通过才持有主密钥；关闭时清零。校验失败一律抛 {@link ShieldException}，
 * 由引导器转成可读提示并以非零码退出。</p>
 */
public final class ShieldGuard implements AutoCloseable {

    private final byte[] master;
    private final String binding;
    private final String appId;
    private boolean closed;

    private ShieldGuard(byte[] master, String binding, String appId) {
        this.master = master;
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
            throw new ShieldException("机器指纹不匹配（machine fingerprint mismatch）");
        }
        String effectiveBinding = payload.bindings().contains(MachineFingerprint.PORTABLE)
                ? MachineFingerprint.PORTABLE
                : bindingLabel;
        byte[] master = ShieldKeyBox.open(keyBox, effectiveBinding,
                CryptoSupport.sha256(verified.payloadBytes()), verified.signature());
        return new ShieldGuard(master, effectiveBinding, appId);
    }

    /**
     * 条目密钥，绑定标签参与派生。
     */
    public byte[] entryKey(String label) {
        checkOpen();
        return KeyDerivation.entryKey(master, binding, label);
    }

    /**
     * 字符串常量密钥，用于被改写字节码的 {@code ShieldStrings#reveal}。
     */
    public byte[] stringKey() {
        return entryKey(ShieldFormat.STRING_LABEL);
    }

    /**
     * 主密钥副本；调用方负责清零。
     */
    public byte[] masterKey() {
        checkOpen();
        return master.clone();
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
            CryptoSupport.zeroize(master);
        }
    }
}
