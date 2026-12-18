package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 受保护 jar 的类加载器：按需解密 class 与资源，明文缓冲在 defineClass 后立即清零。
 *
 * <p>明文类（{@code com.chua.shield.support.*}）与 {@code META-INF/**} 走父加载器/URL，
 * 其余条目按「类名/资源名的 SHA-256」定位密文。</p>
 *
 * <p>加密资源除了 {@link #getResourceAsStream(String)} 直接解密成流外，还会按需解密到进程临时目录
 * （{@code java.io.tmpdir/chua-shield-res-*}）并以 {@code file:} URL 暴露给
 * {@link #getResource(String)} / {@link #getResources(String)}，使 Spring Boot 的
 * {@code ClassPathResource}、静态资源 {@code static/**}、{@code templates/**} 等依赖 URL/目录列出的
 * 资源加载链路在资源加密后仍然可用；类加载器关闭时删除临时目录。</p>
 */
public final class ShieldClassLoader extends URLClassLoader {

    private final ShieldGuard guard;
    private final ZipFile archive;
    private volatile boolean closed;
    private volatile Set<String> resourceIndex;
    private Path resourceDir;
    private boolean resourcesExtracted;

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
        byte[] plain = guard.decrypt(label, sealed);
        try {
            return defineClass(name, plain, 0, plain.length);
        } finally {
            CryptoSupport.zeroize(plain);
        }
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        byte[] sealed = read(ShieldFormat.resourceEntry(name));
        if (sealed != null) {
            String label = "resource:" + name;
            return new ZeroingStream(guard.decrypt(label, sealed));
        }
        if (resourceIndex().contains(name)) {
            try {
                Path extracted = extractAll().resolve(normalize(name));
                return Files.isRegularFile(extracted) ? Files.newInputStream(extracted) : null;
            } catch (IOException e) {
                throw new ShieldException("读取解密资源失败：" + name, e);
            }
        }
        return super.getResourceAsStream(name);
    }

    @Override
    public URL getResource(String name) {
        String normalized = normalize(name);
        if (hasEncrypted(normalized)) {
            try {
                Path root = extractAll();
                Path target = root.resolve(normalized);
                if (Files.exists(target)) {
                    return target.toUri().toURL();
                }
            } catch (IOException e) {
                throw new ShieldException("读取解密资源失败：" + name, e);
            }
        }
        return super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> urls = new ArrayList<>();
        String normalized = normalize(name);
        if (hasEncrypted(normalized)) {
            try {
                Path target = extractAll().resolve(normalized);
                if (Files.exists(target)) {
                    urls.add(target.toUri().toURL());
                }
            } catch (IOException e) {
                throw new ShieldException("读取解密资源失败：" + name, e);
            }
        }
        Enumeration<URL> parent = super.getResources(name);
        while (parent.hasMoreElements()) {
            URL url = parent.nextElement();
            if (!urls.contains(url)) {
                urls.add(url);
            }
        }
        return Collections.enumeration(urls);
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        ShieldStrings.clear();
        ShieldNumbers.clear();
        try {
            super.close();
        } finally {
            archive.close();
            deleteTree(resourceDir);
            resourceDir = null;
        }
    }

    /**
     * 是否存在该逻辑名的加密资源（文件本身，或作为目录前缀下的文件）。
     */
    private boolean hasEncrypted(String normalized) {
        if (read(ShieldFormat.resourceEntry(normalized)) != null) {
            return true;
        }
        Set<String> names = resourceIndex();
        if (names.contains(normalized)) {
            return true;
        }
        String prefix = normalized.endsWith("/") ? normalized : normalized + "/";
        for (String name : names) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 读取加密资源索引（逻辑资源名列表）。
     */
    private Set<String> resourceIndex() {
        Set<String> index = resourceIndex;
        if (index != null) {
            return index;
        }
        synchronized (this) {
            if (resourceIndex != null) {
                return resourceIndex;
            }
            Set<String> names = new LinkedHashSet<>();
            byte[] sealed = read(ShieldFormat.RESOURCE_INDEX_ENTRY);
            if (sealed != null) {
                try {
                    byte[] plain = guard.decrypt(ShieldFormat.RESOURCE_INDEX_LABEL, sealed);
                    String text = new String(plain, StandardCharsets.UTF_8);
                    CryptoSupport.zeroize(plain);
                    for (String line : text.split("\\R")) {
                        String trimmed = line.trim();
                        if (!trimmed.isEmpty()) {
                            names.add(trimmed);
                        }
                    }
                } catch (ShieldException ignored) {
                    // 旧版本保护包没有资源索引，退回仅流式读取
                }
            }
            resourceIndex = Collections.unmodifiableSet(names);
            return resourceIndex;
        }
    }

    /**
     * 把全部加密资源解密到临时目录（按需一次），供 getResource/getResources 返回 file: URL。
     */
    private synchronized Path extractAll() throws IOException {
        if (resourcesExtracted) {
            return resourceDir;
        }
        Path root = Files.createTempDirectory("chua-shield-res-");
        Set<String> names = resourceIndex();
        for (String name : names) {
            String normalized = normalize(name);
            if (normalized.isEmpty() || normalized.startsWith("..") || normalized.contains("/../")) {
                continue;
            }
            byte[] sealed = read(ShieldFormat.resourceEntry(name));
            if (sealed == null) {
                continue;
            }
            byte[] plain = guard.decrypt("resource:" + name, sealed);
            try {
                Path target = root.resolve(normalized).normalize();
                if (!target.startsWith(root)) {
                    continue;
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.write(target, plain);
            } finally {
                CryptoSupport.zeroize(plain);
            }
        }
        resourceDir = root;
        resourcesExtracted = true;
        Path cleanup = root;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(cleanup), "shield-res-cleanup"));
        return root;
    }

    private static String normalize(String name) {
        String value = name == null ? "" : name.replace('\\', '/');
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        return value;
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 忽略清理失败
                }
            });
        } catch (IOException ignored) {
            // 忽略清理失败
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
