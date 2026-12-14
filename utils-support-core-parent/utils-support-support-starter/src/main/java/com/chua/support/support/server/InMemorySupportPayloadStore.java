package com.chua.support.support.server;

import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.spi.SupportPayloadStore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版载荷存储：单机与测试兜底，进程重启即丢。
 *
 * <p>每次 {@link #publish} 生成递增版本与全新分片集并整代保留；客户端拉到一半的旧分片
 * 在版本校验时即被拒，不会拼出新旧混杂的源码。回滚以新版本号重新发布目标源码，
 * 绝不改写历史版本内容。</p>
 */
public final class InMemorySupportPayloadStore implements SupportPayloadStore {

    /** 一代完整载荷：清单 + 已切好的分片集。 */
    private record Generation(SupportManifest manifest, byte[] source, java.util.List<SupportFragment> fragments) {
    }

    private final Map<String, Map<Long, Generation>> generations = new ConcurrentHashMap<>();
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    private final Object publishLock = new Object();

    @Override
    public SupportManifest publish(String objectId, String source, int fragmentSize) {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("objectId 不能为空");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source 不能为空: " + objectId);
        }
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        // 版本分配与整代写入必须同临界区：并发 publish 不得出现“版本2先落盘、版本1后覆盖”的逆序
        synchronized (publishLock) {
            long version = versions.merge(objectId, 1L, Long::sum);
            SupportManifest manifest = SupportManifest.of(objectId, version, bytes, fragmentSize, System.currentTimeMillis());
            java.util.List<SupportFragment> fragments = new ArrayList<>(manifest.fragmentCount());
            for (int i = 0; i < manifest.fragmentCount(); i++) {
                fragments.add(SupportFragment.slice(manifest, bytes, i));
            }
            generations.computeIfAbsent(objectId, ignored -> new LinkedHashMap<>())
                    .put(version, new Generation(manifest, bytes, List.copyOf(fragments)));
            return manifest;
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
                    .max(java.util.Comparator.comparingLong(g -> g.manifest().version()))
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
        if (generation == null || index < 0 || index >= generation.fragments().size()) {
            return null;
        }
        return generation.fragments().get(index);
    }

    @Override
    public java.util.Set<String> objectIds() {
        return java.util.Set.copyOf(generations.keySet());
    }

    @Override
    public List<SupportManifest> versions(String objectId) {
        Map<Long, Generation> history = generations.get(objectId);
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        synchronized (publishLock) {
            return history.values().stream()
                    .sorted(java.util.Comparator.comparingLong(g -> g.manifest().version()))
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

    /**
     * 删除一个对象及其全部版本（台账维护入口）。
     *
     * @param objectId 对象标识
     * @return 删除成功返回 true
     */
    @Override
    public boolean remove(String objectId) {
        synchronized (publishLock) {
            versions.remove(objectId);
            return generations.remove(objectId) != null;
        }
    }
}
