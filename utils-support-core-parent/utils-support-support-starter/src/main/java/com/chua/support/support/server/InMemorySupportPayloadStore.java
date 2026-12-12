package com.chua.support.support.server;

import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.spi.SupportPayloadStore;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版载荷存储：单机与测试兜底，进程重启即丢。
 *
 * <p>每次 {@link #publish} 生成递增版本与全新分片集，旧版本整代替换——
 * 客户端拉到一半的旧分片在版本校验时即被拒，不会拼出新旧混杂的源码。</p>
 */
public final class InMemorySupportPayloadStore implements SupportPayloadStore {

    /** 一代完整载荷：清单 + 已切好的分片集。 */
    private record Generation(SupportManifest manifest, byte[] source, java.util.List<SupportFragment> fragments) {
    }

    private final Map<String, Generation> generations = new ConcurrentHashMap<>();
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
        // 版本分配与整代替换必须同临界区：并发 publish 时不得出现“版本2先落盘、版本1后覆盖”的逆序
        synchronized (publishLock) {
            long version = versions.merge(objectId, 1L, Long::sum);
            SupportManifest manifest = SupportManifest.of(objectId, version, bytes, fragmentSize, System.currentTimeMillis());
            java.util.List<SupportFragment> fragments = new java.util.ArrayList<>(manifest.fragmentCount());
            for (int i = 0; i < manifest.fragmentCount(); i++) {
                fragments.add(SupportFragment.slice(manifest, bytes, i));
            }
            generations.put(objectId, new Generation(manifest, bytes, java.util.List.copyOf(fragments)));
            return manifest;
        }
    }

    @Override
    public SupportManifest current(String objectId) {
        Generation generation = generations.get(objectId);
        return generation == null ? null : generation.manifest();
    }

    @Override
    public SupportFragment fragment(String objectId, long version, int index) {
        Generation generation = generations.get(objectId);
        if (generation == null || generation.manifest().version() != version
                || index < 0 || index >= generation.fragments().size()) {
            return null;
        }
        return generation.fragments().get(index);
    }

    /**
     * 删除一个对象（台账维护入口）。
     *
     * @param objectId 对象标识
     * @return 删除成功返回 true
     */
    public boolean remove(String objectId) {
        versions.remove(objectId);
        return generations.remove(objectId) != null;
    }
}
