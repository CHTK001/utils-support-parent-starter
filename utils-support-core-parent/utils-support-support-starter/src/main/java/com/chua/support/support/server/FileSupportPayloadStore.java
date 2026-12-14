package com.chua.support.support.server;

import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.spi.SupportPayloadStore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文件持久化载荷存储：按对象分目录、按版本落盘源码与清单，重启可恢复并支持回滚。
 *
 * <p>布局：{@code <root>/<objectId>/v<version>.src}（UTF-8 源码）与
 * {@code <root>/<objectId>/v<version>.manifest}（长度分隔的清单字段行）。
 * 发布先写临时文件再原子替换；清单在源码落盘后最后写入，启动时只认清单齐全的版本，
 * 避免半截版本被当作当前版。</p>
 *
 * <p>清单签名仍由服务端发送时补签：本存储只保证版本、源码与清单字段一致，
 * 不持有签发密钥。</p>
 */
public final class FileSupportPayloadStore implements SupportPayloadStore {

    private record Generation(SupportManifest manifest, byte[] source) {
    }

    private final Path root;
    private final Map<String, Map<Long, Generation>> generations = new ConcurrentHashMap<>();
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    private final Object publishLock = new Object();

    /**
     * 构造并加载已有版本。
     *
     * @param root 存储根目录（不存在时创建）
     */
    public FileSupportPayloadStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
            loadAll();
        } catch (IOException e) {
            throw new UncheckedIOException("文件载荷存储初始化失败: " + this.root, e);
        }
    }

    /**
     * 存储根目录。
     *
     * @return 根目录
     */
    public Path root() {
        return root;
    }

    private Path objectDir(String objectId) {
        String safe = objectId.replaceAll("[^A-Za-z0-9._-]", "_");
        return root.resolve(safe);
    }

    private Path sourceFile(String objectId, long version) {
        return objectDir(objectId).resolve("v" + version + ".src");
    }

    private Path manifestFile(String objectId, long version) {
        return objectDir(objectId).resolve("v" + version + ".manifest");
    }

    private void loadAll() throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var stream = Files.list(root)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                String objectId = dir.getFileName().toString();
                try (var files = Files.list(dir)) {
                    for (Path manifestPath : files.filter(p -> p.getFileName().toString().endsWith(".manifest")).toList()) {
                        String name = manifestPath.getFileName().toString();
                        long version;
                        try {
                            version = Long.parseLong(name.substring(1, name.length() - ".manifest".length()));
                        } catch (NumberFormatException ignored) {
                            continue;
                        }
                        Path src = sourceFile(objectId, version);
                        if (!Files.isRegularFile(src)) {
                            continue;
                        }
                        SupportManifest manifest = readManifest(manifestPath, objectId);
                        byte[] bytes = Files.readAllBytes(src);
                        if (manifest == null || !manifest.matchesSource(bytes)) {
                            continue;
                        }
                        generations.computeIfAbsent(objectId, ignored -> new java.util.LinkedHashMap<>())
                                .put(version, new Generation(manifest, bytes));
                        versions.merge(objectId, version, Math::max);
                    }
                }
            }
        }
    }

    private SupportManifest readManifest(Path path, String objectId) {
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.size() != 7) {
                return null;
            }
            return new SupportManifest(objectId,
                    Long.parseLong(lines.get(0)),
                    Integer.parseInt(lines.get(1)),
                    Integer.parseInt(lines.get(2)),
                    Integer.parseInt(lines.get(3)),
                    lines.get(4),
                    Long.parseLong(lines.get(5)),
                    lines.get(6));
        } catch (Exception e) {
            return null;
        }
    }

    private void writeManifest(SupportManifest manifest, Path path) throws IOException {
        List<String> lines = List.of(
                String.valueOf(manifest.version()),
                String.valueOf(manifest.sourceLength()),
                String.valueOf(manifest.fragmentCount()),
                String.valueOf(manifest.fragmentSize()),
                manifest.sourceSha256(),
                String.valueOf(manifest.issuedAt()),
                manifest.signature());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8);
        Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void writeSource(byte[] bytes, Path path) throws IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public SupportManifest publish(String objectId, String source, int fragmentSize) {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("objectId 不能为空");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source 不能为空: " + objectId);
        }
        String id = objectId.trim();
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        synchronized (publishLock) {
            try {
                Files.createDirectories(objectDir(id));
                long version = versions.merge(id, 1L, Long::sum);
                SupportManifest manifest = SupportManifest.of(id, version, bytes, fragmentSize, System.currentTimeMillis());
                writeSource(bytes, sourceFile(id, version));
                writeManifest(manifest, manifestFile(id, version));
                generations.computeIfAbsent(id, ignored -> new java.util.LinkedHashMap<>())
                        .put(version, new Generation(manifest, bytes));
                return manifest;
            } catch (IOException e) {
                throw new UncheckedIOException("发布落盘失败: " + id, e);
            }
        }
    }

    @Override
    public SupportManifest current(String objectId) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null || history.isEmpty()) {
            return null;
        }
        synchronized (publishLock) {
            return history.values().stream()
                    .max(Comparator.comparingLong(g -> g.manifest().version()))
                    .map(Generation::manifest)
                    .orElse(null);
        }
    }

    @Override
    public SupportFragment fragment(String objectId, long version, int index) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null) {
            return null;
        }
        Generation generation = history.get(version);
        if (generation == null || index < 0 || index >= generation.manifest().fragmentCount()) {
            return null;
        }
        return SupportFragment.slice(generation.manifest(), generation.source(), index);
    }

    @Override
    public Set<String> objectIds() {
        return Set.copyOf(generations.keySet());
    }

    @Override
    public List<SupportManifest> versions(String objectId) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        synchronized (publishLock) {
            return history.values().stream()
                    .sorted(Comparator.comparingLong(g -> g.manifest().version()))
                    .map(Generation::manifest)
                    .toList();
        }
    }

    @Override
    public SupportManifest manifest(String objectId, long version) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null) {
            return null;
        }
        Generation generation = history.get(version);
        return generation == null ? null : generation.manifest();
    }

    @Override
    public String source(String objectId, long version) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null) {
            return null;
        }
        Generation generation = history.get(version);
        return generation == null ? null : new String(generation.source(), StandardCharsets.UTF_8);
    }

    @Override
    public boolean remove(String objectId) {
        synchronized (publishLock) {
            boolean existed = generations.remove(objectId) != null;
            versions.remove(objectId);
            if (!existed) {
                return false;
            }
            try {
                Path dir = objectDir(objectId);
                if (Files.isDirectory(dir)) {
                    List<Path> files = new ArrayList<>();
                    try (var stream = Files.walk(dir)) {
                        stream.filter(Files::isRegularFile).forEach(files::add);
                    }
                    for (Path file : files) {
                        Files.deleteIfExists(file);
                    }
                    Files.deleteIfExists(dir);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("删除对象落盘失败: " + objectId, e);
            }
            return true;
        }
    }
}
