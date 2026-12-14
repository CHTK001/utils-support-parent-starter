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
    void ttlExplicitlyRefused(@TempDir File dir) {
        FileKvEngine kv = new FileKvEngine(new File(dir, "kv3.tsv"));
        try {
            assertFalse(kv.supportsTtl());
            assertThrows(UnsupportedOperationException.class, () -> kv.put("k", "v", Duration.ofHours(1)));
            assertThrows(UnsupportedOperationException.class, () -> kv.ttl("k"));
            assertThrows(UnsupportedOperationException.class, () -> kv.expire("k", 60));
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
