package com.chua.common.support.concurrent.offset;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OffsetStore} 门户测试：file 实现的真实持久化往返。
 *
 * <p>门户入口 = {@code ServiceProvider.of(OffsetStore.class).getNewExtension("file", config)}
 * （实现需 {@link OffsetConfig} 入参，属带参 SPI 形态）；
 * 断言落在「初始 0、incrementAndGet/reset 落盘、新 store 同目录重载、remove 语义、
 * truncate 清文件与缓存、非持久化不落盘」上。</p>
 */
class OffsetStoreTest {

    private static OffsetStore store(Path dir, boolean persistent) {
        OffsetConfig cfg = OffsetConfig.createDefault().setBasePath(dir).setPersistent(persistent);
        OffsetStore store = ServiceProvider.of(OffsetStore.class).getNewExtension(cfg.getProvider(), cfg);
        assertNotNull(store, "file OffsetStore 必须可经 SPI 创建");
        store.start();
        return store;
    }

    @Test
    void fileProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(OffsetStore.class).getExtensions();
        assertEquals(Set.of("FILE"), names, "注册表必须只有 FILE，实际 " + names);
        assertNull(ServiceProvider.of(OffsetStore.class).getExtension("no-such-offset"),
                "未知类型必须返回 null");
    }

    @Test
    void incrementResetAndReloadFromFile(@TempDir Path dir) {
        OffsetStore store = store(dir, true);
        Offset offset = store.getOffset("sub-a");
        assertEquals("sub-a", offset.subscriberId());
        assertEquals(0, offset.value(), "新订阅者初始值必须为 0");
        assertEquals(1, offset.incrementAndGet());
        assertEquals(2, offset.incrementAndGet());
        offset.reset(100);
        assertEquals(100, offset.value());
        assertTrue(Files.exists(dir.resolve("sub-a.offset")), "落盘文件必须存在");
        assertEquals(offset, store.getOffset("sub-a"), "同 store 内重复取必须是同一 Offset 实例（缓存）");

        // 新 store 同目录：FileOffset 构造时从文件重载
        OffsetStore reloaded = store(dir, true);
        assertEquals(100, reloaded.getOffset("sub-a").value(),
                "新 store 必须从 .offset 文件重载到 100");
        reloaded.close();
        store.close();
    }

    @Test
    void removeOffsetReturnsRemovedAndReloadsFromFile(@TempDir Path dir) {
        OffsetStore store = store(dir, true);
        Offset offset = store.getOffset("sub-a");
        offset.reset(100);

        Offset removed = store.removeOffset("sub-a");
        assertNotNull(removed, "存在的订阅者移除必须返回原 Offset");
        assertEquals(100, removed.value());
        assertNull(store.removeOffset("sub-a"), "重复移除必须返回 null");
        // 真实语义：remove 只摘缓存并关句柄，文件仍在；再次 getOffset 经文件重载（不是从 0 开始）
        assertEquals(100, store.getOffset("sub-a").value(),
                "移除缓存后再次获取必须从落盘文件重载");
        store.close();
    }

    @Test
    void truncateClearsCacheAndFiles(@TempDir Path dir) throws Exception {
        OffsetStore store = store(dir, true);
        store.getOffset("sub-a").reset(7);
        store.getOffset("sub-b").incrementAndGet();
        assertTrue(Files.exists(dir.resolve("sub-a.offset")));

        store.truncate();
        assertFalse(Files.exists(dir.resolve("sub-a.offset")), "truncate 必须删落盘文件");
        assertFalse(Files.exists(dir.resolve("sub-b.offset")));
        assertEquals(0, store.getOffset("sub-a").value(), "truncate 后必须从 0 开始");
        store.close();
    }

    @Test
    void nonPersistentStoreKeepsValueInMemoryOnly(@TempDir Path dir) {
        OffsetStore store = store(dir, false);
        Offset offset = store.getOffset("sub-b");
        assertEquals(1, offset.incrementAndGet());
        assertFalse(Files.exists(dir.resolve("sub-b.offset")),
                "非持久化模式不得落盘");
        offset.reset(55);
        assertEquals(55, offset.value());
        assertFalse(Files.exists(dir.resolve("sub-b.offset")));
        store.close();
    }
}
