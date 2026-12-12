package com.chua.common.support.wal;

import com.chua.common.support.datasource.wal.WalStoreConfig;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WalFileSystem} 门户测试：wal-kv 实现真实追加/读取/恢复。
 *
 * <p>门户入口 = {@code ServiceProvider.of(WalFileSystem.class).getNewExtension("wal-kv", config)}
 * （实现需 {@link WalStoreConfig} 入参）；底层为 {@code SegmentWalLog} 分片文件。
 * 断言落在「注册表、LSN 单调递增从 1 起、按 LSN 精确读回 op/payload、不存 LSN 返回空、
 * 分片列表、checkpoint 推进、批量追加返回末 LSN、关后同目录重开恢复」上。
 * 注意 {@code currentLsn()} 为构造期快照（append 后不实时更新），重开时才与文件一致，
 * 故实时进度以 append 返回值为准、不按 currentLsn() 的当下值断言。</p>
 */
class WalFileSystemTest {

    private static final byte OP_KV = 0x01;

    private static WalStoreConfig config(Path dir) {
        return WalStoreConfig.builder().baseDir(dir).namespace("portal-ns").build();
    }

    private static WalFileSystem open(Path dir) throws Exception {
        WalFileSystem fs = ServiceProvider.of(WalFileSystem.class).getNewExtension("wal-kv", config(dir));
        assertNotNull(fs, "wal-kv 实现必须可经 SPI 创建");
        return fs;
    }

    private static byte[] kv(String key, String value) {
        return KvWalFileSystem.encode(key, value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void allWalBackendsAreRegistered() {
        Set<String> names = ServiceProvider.of(WalFileSystem.class).getExtensions();
        for (String expected : new String[]{"WAL-KV", "WAL-TS", "WAL-VEC", "WAL-FILESEARCH", "WAL-JDBC"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        assertNull(ServiceProvider.of(WalFileSystem.class).getExtension("no-such-wal"),
                "未知后端必须返回 null");
    }

    @Test
    void appendAssignsMonotonicLsnAndReadsBack(@TempDir Path dir) throws Exception {
        WalFileSystem fs = open(dir);
        try {
            assertEquals("wal-1", fs.getType());
            long l1 = fs.append(OP_KV, kv("k1", "v1"));
            long l2 = fs.append(OP_KV, kv("k2", "v2"));
            assertEquals(1, l1, "首条 LSN 必须从 1 起");
            assertEquals(2, l2, "LSN 必须单调递增");

            Optional<WalRecord> r1 = fs.readByLsn(l1);
            assertTrue(r1.isPresent(), "刚写入的 LSN 必须可读回");
            assertEquals(1, r1.get().lsn());
            assertEquals(OP_KV, r1.get().op());
            assertTrue(r1.get().payload() != null && r1.get().payload().length > 0,
                    "payload 必须非空（kv 编码含键长+键+值长+值）");
            assertFalse(fs.readByLsn(999999).isPresent(), "不存在的 LSN 必须返回空而非抛错");

            fs.sync();
            assertFalse(fs.listSegments().isEmpty(), "同步后必须有分片文件");
            assertNotNull(fs.currentSegment(), "活跃分片不得为 null");
        } finally {
            fs.close();
        }
    }

    @Test
    void checkpointAdvancesAndBatchReturnsLastLsn(@TempDir Path dir) throws Exception {
        WalFileSystem fs = open(dir);
        try {
            long l1 = fs.append(OP_KV, kv("k1", "v1"));
            fs.append(OP_KV, kv("k2", "v2"));
            fs.markCheckpoint(l1);
            CheckpointMeta meta = fs.loadCheckpoint();
            assertNotNull(meta);
            assertEquals(l1, meta.checkpointLsn(), "checkpoint 必须推进到 mark 的 LSN");

            long last = fs.appendBatch(List.of(
                    new WalFileSystem.WalBatchEntry(OP_KV, kv("k3", "v3")),
                    new WalFileSystem.WalBatchEntry(OP_KV, kv("k4", "v4"))));
            assertEquals(4, last, "批量追加必须返回末条 LSN");
            assertEquals(0, fs.appendBatch(List.of()), "空批量必须返回 0 而不是抛错");
            assertTrue(fs.readByLsn(4).isPresent());
        } finally {
            fs.close();
        }
        assertTrue(Files.exists(dir.resolve("_wal")), "关后分片目录必须保留（close 不删文件）");
    }

    @Test
    void reopenRecoversRecordsFromDisk(@TempDir Path dir) throws Exception {
        WalFileSystem fs = open(dir);
        long l1 = fs.append(OP_KV, kv("persist", "yes"));
        fs.sync();
        fs.close();

        WalFileSystem reopened = open(dir);
        try {
            Optional<WalRecord> recovered = reopened.readByLsn(l1);
            assertTrue(recovered.isPresent(), "重开后已落盘记录必须可恢复读取");
            assertEquals(l1, recovered.get().lsn());
            assertEquals(1, reopened.currentLsn(),
                    "重开时 currentLsn 与文件一致（构造期快照语义）");
            reopened.compact();
            assertTrue(reopened.readByLsn(l1).isPresent(),
                    "compact 后未过 checkpoint 的记录不得丢失");
        } finally {
            reopened.close();
        }
    }
}
