package com.chua.datasource.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileKvEngine} 门户测试：文件落盘 KV 的真实读写与重启回读。
 *
 * <p>门户口径：只经 {@link KvEngine} 契约与 SPI 取用使用；
 * 断言落在「写进去能读到、重启后还在、删掉就没了、TTL 显式拒绝」。</p>
 */
class FileKvEngineTest {

    @Test
    void spiResolvesFileKv(@TempDir File dir) {
        KvEngine kv = ServiceProvider.of(KvEngine.class).getExtension("file");
        assertNotNull(kv, "file KvEngine 必须已注册");
        assertEquals("FileKvEngine", kv.getClass().getSimpleName());
    }

    @Test
    void roundTripAndRestart(@TempDir File dir) throws Exception {
        File f = new File(dir, "kv.tsv");
        FileKvEngine kv = new FileKvEngine(f);
        try {
            kv.put("user:1", "张三");
            kv.put("user:2", "李四");
            assertEquals("张三", kv.get("user:1"));
            assertTrue(kv.containsKey("user:2"));
            assertEquals(1L, kv.incr("cnt"));
            assertEquals(2L, kv.incr("cnt"));
            Map<String, String> users = kv.findAllByPrefix("user:");
            assertEquals(2, users.size(), users.toString());
            // 落盘文件真实存在且格式为 key=value 行
            assertTrue(Files.exists(f.toPath()));
        } finally {
            kv.close();
        }
        // 重启回读：新实例同文件必须读到旧数据
        FileKvEngine reopened = new FileKvEngine(f);
        try {
            assertEquals("张三", reopened.get("user:1"));
            assertEquals("2", reopened.get("cnt"));
            assertTrue(reopened.delete("user:1"));
            assertFalse(reopened.containsKey("user:1"));
            assertNull(reopened.get("user:1"));
        } finally {
            reopened.close();
        }
        // 删除已落盘：再开实例仍无该键
        FileKvEngine third = new FileKvEngine(f);
        try {
            assertFalse(third.containsKey("user:1"));
            assertEquals("李四", third.get("user:2"));
        } finally {
            third.close();
        }
    }

    @Test
    void valueWithEqualsAndNullPut(@TempDir File dir) {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv2.tsv"));
        try {
            kv.put("expr", "a=b=c");
            assertEquals("a=b=c", kv.get("expr"));
            kv.put("expr", null);
            assertNull(kv.get("expr"), "value 为 null 等效于删除");
        } finally {
            kv.close();
        }
    }

    @Test
    void ttlSupportedAndExpires(@TempDir File dir) throws Exception {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv3.tsv"));
        try {
            assertTrue(kv.supportsTtl(), "FileKvEngine 现已支持 TTL（尾段落盘）");
            assertThrows(IllegalArgumentException.class, () -> kv.put("k", "v", null));
            assertThrows(IllegalArgumentException.class, () -> kv.put("k", "v", Duration.ZERO));
            kv.put("noexpire", "v");
            assertEquals(-1L, kv.ttl("noexpire"), "永不过期键回 -1");
            assertEquals(-2L, kv.ttl("missing"), "不存在键回 -2");

            kv.put("short", "v", Duration.ofMillis(80));
            assertEquals("v", kv.get("short"));
            long remain = kv.ttl("short");
            assertTrue(remain >= 0 && remain <= 1, "剩余秒数应在 [0,1]，实际 " + remain);
            Thread.sleep(160);
            assertNull(kv.get("short"), "过期键读不到");
            assertFalse(kv.containsKey("short"), "过期键 containsKey 为假");
            assertEquals(-2L, kv.ttl("short"), "过期键 ttl 回 -2");

            kv.expire("noexpire", 3600);
            long after = kv.ttl("noexpire");
            assertTrue(after > 3500 && after <= 3600, "expire 后剩余应近 3600，实际 " + after);
            assertThrows(IllegalStateException.class, () -> kv.expire("missing", 60));
            assertThrows(IllegalArgumentException.class, () -> kv.expire("noexpire", 0));
        } finally {
            kv.close();
        }
        // 重启回读：带 TTL 的键尾段落盘，重启后过期时间不丢
        FileKvEngine kv2 = new FileKvEngine(new File(dir, "kv3.tsv"));
        try {
            assertEquals("v", kv2.get("noexpire"));
            assertTrue(kv2.ttl("noexpire") > 3500, "重启后 TTL 尾段必须还在");
        } finally {
            kv2.close();
        }
    }

    @Test
    void ttlTailPersistsAndOldFormatReads(@TempDir File dir) throws Exception {
        File f = new File(dir, "old-format.tsv");
        // 旧两段格式手写：无 TTL 键 + 带尾段键混排
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(f.toPath(), "plain=hello\nwithttl=world\t" + future + "\n", java.nio.charset.StandardCharsets.UTF_8);
        FileKvEngine kv = new FileKvEngine(f);
        try {
            assertEquals("hello", kv.get("plain"), "旧两段行必须可读");
            assertEquals(-1L, kv.ttl("plain"));
            assertEquals("world", kv.get("withttl"), "带尾段行读出纯值");
            assertTrue(kv.ttl("withttl") > 3500, "尾段过期时间必须解析");
        } finally {
            kv.close();
        }
    }

    @Test
    void compareAndSetSemantics(@TempDir File dir) {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv-cas.tsv"));
        try {
            assertTrue(kv.supportsCompareAndSet());
            // 不存在时 expected=null 才能创建（ KvEngine 契约：条件创建必须带 TTL）
            assertTrue(kv.compareAndSet("cas:k", null, "v1", Duration.ofHours(1)));
            assertEquals("v1", kv.get("cas:k"));
            // 期望不符不覆盖
            org.junit.jupiter.api.Assertions.assertFalse(kv.compareAndSet("cas:k", "wrong", "v2", null));
            assertEquals("v1", kv.get("cas:k"));
            // 期望相符才更新
            assertTrue(kv.compareAndSet("cas:k", "v1", "v2", null));
            assertEquals("v2", kv.get("cas:k"));
            // newValue=null 删除
            assertTrue(kv.compareAndSet("cas:k", "v2", null, null));
            assertNull(kv.get("cas:k"));
            // 带 ttl 条件创建现在允许（落盘尾段），且 ttl 落盘后 ttl() 可读回
            assertTrue(kv.compareAndSet("cas:x", null, "v", java.time.Duration.ofHours(1)));
            assertEquals("v", kv.get("cas:x"));
            assertTrue(kv.ttl("cas:x") > 3500, "CAS 带 TTL 创建后剩余应近 3600");
            // 条件创建不带 ttl 按契约拒绝且不写入
            assertThrows(IllegalArgumentException.class, () -> kv.compareAndSet("cas:y", null, "v", null));
            assertNull(kv.get("cas:y"));
        } finally {
            kv.close();
        }
    }

    @Test
    void concurrentIncrNoLoss(@TempDir File dir) throws Exception {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv-cc.tsv"));
        try {
            int threads = 8;
            int perThread = 50;
            java.util.concurrent.ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(threads, threads,
                    0L, java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>());
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        kv.incr("cc:counter");
                        kv.put("cc:t" + tid + ":" + i, "v");
                    }
                    return null;
                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            }
            pool.shutdown();
            assertEquals((long) threads * perThread, kv.incr("cc:counter") - 1L);
            assertEquals((long) threads * perThread, kv.findAllByPrefix("cc:t").size());
        } finally {
            kv.close();
        }
    }

    @Test
    void keyValidation(@TempDir File dir) {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv4.tsv"));
        try {
            assertThrows(IllegalArgumentException.class, () -> kv.put(null, "v"));
            assertThrows(IllegalArgumentException.class, () -> kv.put(" ", "v"));
            assertThrows(IllegalArgumentException.class, () -> kv.put("a\tb", "v"));
            assertThrows(IllegalArgumentException.class, () -> kv.get(null));
        } finally {
            kv.close();
        }
    }
}
