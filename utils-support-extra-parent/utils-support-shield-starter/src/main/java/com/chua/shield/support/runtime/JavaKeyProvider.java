package com.chua.shield.support.runtime;

import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.crypto.KeyDerivation;
import com.chua.shield.support.crypto.ShieldKeyBox;

/**
 * JVM 内密钥提供者（默认）：主密钥解在 JVM 堆内，按条目身份派生条目密钥。
 */
public final class JavaKeyProvider implements ShieldKeyProvider {

    private final byte[] master;
    private final String binding;
    private boolean closed;

    public JavaKeyProvider(byte[] keyBox, String binding, byte[] licenseDigest, byte[] licenseSignature) {
        this.binding = binding;
        this.master = ShieldKeyBox.open(keyBox, binding, licenseDigest, licenseSignature);
    }

    @Override
    public String name() {
        return "java";
    }

    @Override
    public byte[] decrypt(String label, byte[] sealed) {
        if (closed) {
            throw new com.chua.shield.support.ShieldException("密钥提供者已关闭（key provider is closed）");
        }
        byte[] entryKey = KeyDerivation.entryKey(master, binding, label);
        try {
            return AesGcm.open(entryKey, sealed, CryptoSupport.ascii(label));
        } finally {
            CryptoSupport.zeroize(entryKey);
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
