package com.chua.common.support.vector;

import com.chua.common.support.datasource.wal.WalStoreConfig;
import com.chua.common.support.datasource.wal.WalStoreEnvDetector;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RuntimeDetector} 门户测试：wal-store-detector 的环境自检与配置计算。
 *
 * <p>门户入口 = {@code ServiceProvider.of(RuntimeDetector.class)} 注册表与
 * {@link WalStoreEnvDetector#detect} 的配置计算（纯运行时探针，无外部状态）。
 * 断言落在「注册表、恒可用、优先级 0、shardCount 钳制在 [10,200]、
 * segmentBytes 为 SSD/HDD 两档之一、命名空间透传、null baseDir 回落 ./wal-data」上。</p>
 */
class RuntimeDetectorTest {

    @Test
    void walStoreDetectorIsRegisteredAndAlwaysAvailable() {
        Set<String> names = ServiceProvider.of(RuntimeDetector.class).getExtensions();
        assertTrue(names.contains("WAL-STORE-DETECTOR"),
                "注册表必须含 WAL-STORE-DETECTOR，实际 " + names);
        RuntimeDetector detector = ServiceProvider.of(RuntimeDetector.class).getExtension("wal-store-detector");
        assertNotNull(detector);
        assertEquals(WalStoreEnvDetector.class, detector.getClass());
        assertEquals("wal-store-detector", detector.name());
        assertTrue(detector.isAvailable(), "wal-store-detector 恒可用");
        assertEquals(0, detector.priority());
        assertNull(ServiceProvider.of(RuntimeDetector.class).getExtension("no-such-detector"),
                "未知探测器必须返回 null");
    }

    @Test
    void detectProducesClampedConfigFromEnvironment(@TempDir Path dir) {
        WalStoreEnvDetector detector = new WalStoreEnvDetector();
        WalStoreConfig cfg = detector.detect(dir);
        assertNotNull(cfg);
        assertTrue(cfg.shardCount() >= 10 && cfg.shardCount() <= 200,
                "shardCount 必须钳制在 [10,200]，实际 " + cfg.shardCount());
        long segMB = cfg.segmentBytes() / (1024 * 1024);
        assertTrue(segMB == 50 || segMB == 100,
                "segmentBytes 必须为 HDD 50MB 或 SSD 100MB 两档，实际 " + segMB + "MB");
        assertEquals(Runtime.getRuntime().availableProcessors(), cfg.cpuCores(),
                "cpuCores 必须取本机可用处理器数");
        assertEquals(dir, cfg.baseDir());
        assertEquals("default", cfg.namespace(), "默认命名空间必须为 default");
        if (cfg.isSSD()) {
            assertEquals(2048, cfg.flushBatchSize(), "SSD 批量必须激进（2048）");
            assertEquals(1000L, cfg.flushIntervalMs());
        } else {
            assertEquals(1024, cfg.flushBatchSize(), "HDD 批量必须保守（1024）");
            assertEquals(5000L, cfg.flushIntervalMs());
        }
    }

    @Test
    void detectWithNamespaceAndNullBaseDir(@TempDir Path dir) {
        WalStoreEnvDetector detector = new WalStoreEnvDetector();
        WalStoreConfig named = detector.detect(dir, "my-ns");
        assertEquals("my-ns", named.namespace(), "命名空间必须透传");
        assertEquals(dir, named.baseDir());

        WalStoreConfig fallback = detector.detect(null);
        assertEquals(Path.of("./wal-data"), fallback.baseDir(),
                "null baseDir 必须回落 ./wal-data 而不是 NPE 或空路径");
    }
}
