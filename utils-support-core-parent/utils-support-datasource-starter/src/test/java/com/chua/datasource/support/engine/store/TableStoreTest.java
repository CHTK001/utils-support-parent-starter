package com.chua.datasource.support.engine.store;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TableStore} 门户测试：heap（默认）与 mmap 两实现的整表承载语义。
 *
 * <p>门户入口 = SPI 按名取实现后的 {@code open/replace/closeTable/close}。
 * 断言落在业务结论上：注册表、同一表名恒返回同一列表实例（引擎靠引用身份判替换）、
 * 列表可变、heap 的 replace 直接采纳传入实例（历史语义，引用变化）、
 * mmap 的 replace 内容覆盖但引用不变（契约默认口径）、未知名称回落默认 heap。</p>
 */
class TableStoreTest {

    @Test
    void heapAndMmapAreRegistered() {
        Set<String> names = ServiceProvider.of(TableStore.class).getExtensions();
        assertTrue(names.contains("HEAP"), "注册表必须含 HEAP，实际 " + names);
        assertTrue(names.contains("MMAP"), "注册表必须含 MMAP，实际 " + names);
        TableStore heap = ServiceProvider.of(TableStore.class).getExtension("heap");
        assertNotNull(heap);
        assertEquals("heap", heap.name());
        assertEquals(HeapTableStore.class, heap.getClass());
        TableStore fallback = ServiceProvider.of(TableStore.class).getExtension("no-such-store");
        assertNotNull(fallback, "@SpiDefault 回落必须给出 HeapTableStore 而非 null");
        assertEquals(HeapTableStore.class, fallback.getClass());
    }

    @Test
    void openReturnsSameMutableInstance() {
        TableStore heap = ServiceProvider.of(TableStore.class).getExtension("heap");
        List<Object> rows = heap.open("users");
        rows.add("a");
        assertSame(rows, heap.open("users"), "同一表名必须恒返回同一列表实例");
        assertEquals(1, heap.open("users").size());
        heap.close();
    }

    @Test
    void heapReplaceAdoptsPassedInstance() {
        TableStore heap = ServiceProvider.of(TableStore.class).getExtension("heap");
        List<Object> rows = heap.open("users");
        rows.add("a");
        List<Object> replacement = new java.util.ArrayList<>(List.of("x", "y"));
        heap.replace("users", replacement);
        assertEquals(List.of("x", "y"), heap.open("users"));
        assertSame(replacement, heap.open("users"),
                "heap 直接采纳传入实例（历史 Map#put 语义），与 mmap 的内容覆盖口径不同");
        heap.close();
    }

    @Test
    void mmapReplaceCoversContentKeepingInstance() {
        TableStore mmap = ServiceProvider.of(TableStore.class).getExtension("mmap");
        assertNotNull(mmap);
        assertEquals("mmap", mmap.name());
        List<Object> rows = mmap.open("users");
        rows.add("a");
        assertSame(rows, mmap.open("users"), "同一表名必须恒返回同一列表实例");
        mmap.replace("users", List.of("x", "y"));
        assertEquals(List.of("x", "y"), mmap.open("users"), "替换后内容必须整体覆盖");
        assertSame(rows, mmap.open("users"),
                "mmap 的 replace 必须内容覆盖且引用不变（引擎引用身份判断依赖此口径）");
        mmap.close();
    }

    @Test
    void closeTableDropsTable() {
        TableStore heap = ServiceProvider.of(TableStore.class).getExtension("heap");
        heap.open("users").add("a");
        assertEquals(1, heap.open("users").size());
        heap.closeTable("users");
        assertTrue(heap.open("users").isEmpty(), "closeTable 后表必须为空（新实例）");
        heap.close();
    }
}
