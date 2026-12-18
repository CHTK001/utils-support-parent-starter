package com.chua.shield.support.spi;

import com.chua.shield.support.ShieldException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/**
 * 归档输入源工厂：自动区分解包目录与 zip/jar/war 文件。
 */
public final class ShieldSources {

    private ShieldSources() {
    }

    /**
     * 打开输入源（目录或归档文件）；调用方负责 close。
     */
    public static ArchiveSource open(Path input) {
        Path path = input.toAbsolutePath().normalize();
        if (Files.isDirectory(path)) {
            return new DirectorySource(path);
        }
        if (!Files.isRegularFile(path)) {
            throw new ShieldException("输入不存在：" + path);
        }
        try {
            return new ZipSource(path);
        } catch (IOException e) {
            throw new ShieldException("读取输入归档失败：" + path, e);
        }
    }

    /** zip/jar/war 文件源。 */
    private static final class ZipSource implements ArchiveSource {
        private final Path path;
        private final JarFile jar;
        private final Manifest manifest;
        private final Set<String> names;

        private ZipSource(Path path) throws IOException {
            this.path = path;
            this.jar = new JarFile(path.toFile());
            this.manifest = jar.getManifest();
            Set<String> entries = new LinkedHashSet<>();
            Enumeration<? extends java.util.zip.ZipEntry> iterator = jar.entries();
            while (iterator.hasMoreElements()) {
                java.util.zip.ZipEntry entry = iterator.nextElement();
                if (!entry.isDirectory()) {
                    entries.add(entry.getName());
                }
            }
            this.names = java.util.Collections.unmodifiableSet(entries);
        }

        @Override
        public String fileName() {
            return path.getFileName().toString();
        }

        @Override
        public boolean directory() {
            return false;
        }

        @Override
        public Manifest manifest() {
            return manifest;
        }

        @Override
        public Set<String> entryNames() {
            return names;
        }

        @Override
        public byte[] read(String name) {
            java.util.zip.ZipEntry entry = jar.getJarEntry(name);
            if (entry == null) {
                return null;
            }
            try (InputStream in = jar.getInputStream(entry)) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new ShieldException("读取条目失败：" + name, e);
            }
        }

        @Override
        public void close() {
            try {
                jar.close();
            } catch (IOException ignored) {
                // 忽略关闭异常
            }
        }
    }

    /** 解包目录源（Gradle/Maven 输出目录、Spring Boot/Quarkus 解包布局）。 */
    private static final class DirectorySource implements ArchiveSource {
        private final Path root;
        private final Manifest manifest;
        private final Set<String> names;

        private DirectorySource(Path root) {
            this.root = root;
            Set<String> entries = new LinkedHashSet<>();
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    entries.add(root.relativize(file).toString().replace('\\', '/'));
                }
            } catch (IOException e) {
                throw new ShieldException("读取目录失败：" + root, e);
            }
            this.names = java.util.Collections.unmodifiableSet(new java.util.TreeSet<>(entries));
            Manifest parsed = null;
            Path manifestFile = root.resolve("META-INF/MANIFEST.MF");
            if (Files.isRegularFile(manifestFile)) {
                try (InputStream in = Files.newInputStream(manifestFile)) {
                    parsed = new Manifest(in);
                } catch (IOException ignored) {
                    parsed = null;
                }
            }
            this.manifest = parsed;
        }

        @Override
        public String fileName() {
            return root.getFileName() == null ? root.toString() : root.getFileName().toString();
        }

        @Override
        public boolean directory() {
            return true;
        }

        @Override
        public Manifest manifest() {
            return manifest;
        }

        @Override
        public Set<String> entryNames() {
            return names;
        }

        @Override
        public byte[] read(String name) {
            if (!names.contains(name)) {
                return null;
            }
            try {
                return Files.readAllBytes(root.resolve(name));
            } catch (IOException e) {
                throw new ShieldException("读取条目失败：" + name, e);
            }
        }
    }
}
