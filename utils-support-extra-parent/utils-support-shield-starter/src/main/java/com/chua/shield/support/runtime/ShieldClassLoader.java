package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 受保护 jar 的类加载器：按需解密 class 与资源，明文缓冲在 defineClass 后立即清零。
 *
 * <p>明文类（{@code com.chua.shield.support.*}）与 {@code META-INF/**} 走父加载器/URL，
 * 其余条目按「类名/资源名的 SHA-256」定位密文。</p>
 */
public final class ShieldClassLoader extends URLClassLoader {

    private final ShieldGuard guard;
    private final ZipFile archive;
    private volatile boolean closed;

    public ShieldClassLoader(Path jar, URL[] urls, ClassLoader parent, ShieldGuard guard) throws IOException {
        super(urls, parent);
        this.guard = guard;
        this.archive = new ZipFile(jar.toFile());
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] sealed = read(ShieldFormat.classEntry(name));
        if (sealed == null) {
            return super.findClass(name);
        }
        String label = "class:" + name;
        byte[] key = guard.entryKey(label);
        if (Boolean.getBoolean("shield.debug")) {
            System.err.println("[shield-debug] load " + name
                    + " binding=" + guard.binding()
                    + " key=" + CryptoSupport.hex(CryptoSupport.sha256(key)));
        }
        byte[] plain;
        try {
            plain = AesGcm.open(key, sealed, CryptoSupport.ascii(label));
        } finally {
            CryptoSupport.zeroize(key);
        }
        try {
            return defineClass(name, plain, 0, plain.length);
        } finally {
            CryptoSupport.zeroize(plain);
        }
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        byte[] sealed = read(ShieldFormat.resourceEntry(name));
        if (sealed == null) {
            return super.getResourceAsStream(name);
        }
        String label = "resource:" + name;
        byte[] key = guard.entryKey(label);
        byte[] plain;
        try {
            plain = AesGcm.open(key, sealed, CryptoSupport.ascii(label));
        } finally {
            CryptoSupport.zeroize(key);
        }
        return new ZeroingStream(plain);
    }

    @Override
    public URL getResource(String name) {
        if (read(ShieldFormat.resourceEntry(name)) != null) {
            // 加密资源只能以流的形式提供，无法给出稳定的 file/jar URL
            return null;
        }
        return super.getResource(name);
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        ShieldStrings.clear();
        try {
            super.close();
        } finally {
            archive.close();
        }
    }

    private byte[] read(String entryName) {
        if (closed) {
            throw new ShieldException("类加载器已关闭（class loader is closed）");
        }
        synchronized (archive) {
            ZipEntry entry = archive.getEntry(entryName);
            if (entry == null) {
                return null;
            }
            try (InputStream in = archive.getInputStream(entry)) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new ShieldException("读取加密条目失败：" + entryName, e);
            }
        }
    }

    /**
     * 关闭时清零底层缓冲。
     */
    private static final class ZeroingStream extends ByteArrayInputStream {

        private ZeroingStream(byte[] data) {
            super(data);
        }

        @Override
        public void close() throws IOException {
            CryptoSupport.zeroize(buf);
            super.close();
        }
    }
}
