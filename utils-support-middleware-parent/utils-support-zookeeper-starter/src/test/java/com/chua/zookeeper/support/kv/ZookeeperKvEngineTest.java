package com.chua.zookeeper.support.kv;

import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.zookeeper.support.client.ZookeeperClient;
import org.apache.zookeeper.server.ServerCnxnFactory;
import org.apache.zookeeper.server.ZooKeeperServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ZookeeperKvEngine} 的门户测试：本机起一个**真实 ZooKeeper 服务端**（JDK 内嵌于
 * {@code zookeeper} 依赖，不额外引入 curator-test），经 Curator 走真实网络读写。
 *
 * <p>断言落在业务结论上：读回值、覆盖写只剩一个值、并发自增不丢计数、
 * 前缀查询的过滤与种子解码、缺根返回空、以及经 SPI 名 {@code zookeeper} 取实例可用。</p>
 */
class ZookeeperKvEngineTest {

    private static ServerCnxnFactory factory;
    private static ZooKeeperServer server;
    private static Path dataDir;
    private static String connectString;

    private ZookeeperClient client;
    private ZookeeperKvEngine engine;

    @BeforeAll
    static void startServer() throws Exception {
        dataDir = Files.createTempDirectory("zk-kv-test");
        File dir = dataDir.toFile();
        server = new ZooKeeperServer(dir, dir, 2000);
        factory = ServerCnxnFactory.createFactory();
        factory.configure(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 60);
        factory.startup(server);
        connectString = "127.0.0.1:" + factory.getLocalPort();
    }

    @AfterAll
    static void stopServer() throws Exception {
        if (factory != null) {
            factory.shutdown();
        }
        if (server != null) {
            server.shutdown();
        }
        deleteQuietly(dataDir);
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try (var walk = Files.walk(path)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 临时目录清理失败不影响结论
                }
            });
        } catch (Exception ignored) {
            // 同上
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        client = ZookeeperClient.builder()
                .connectString(connectString)
                .sessionTimeoutMs(30000)
                .connectionTimeoutMs(15000)
                .build()
                .start()
                .blockUntilConnected();
        engine = new ZookeeperKvEngine(client, "/test-kv");
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
        if (client != null) {
            client.close();
        }
    }

    @Test
    void putGetContainsDelete() {
        assertNull(engine.get("token:1"), "不存在的 key 返回 null");
        assertFalse(engine.containsKey("token:1"));

        engine.put("token:1", "abc123");
        assertEquals("abc123", engine.get("token:1"));
        assertTrue(engine.containsKey("token:1"));

        assertTrue(engine.delete("token:1"), "删除已存在的 key 返回 true");
        assertNull(engine.get("token:1"));
        assertFalse(engine.delete("token:1"), "重复删除返回 false");
    }

    @Test
    void putOverwritesValue() {
        engine.put("cfg:name", "v1");
        engine.put("cfg:name", "v2");
        assertEquals("v2", engine.get("cfg:name"), "同 key 覆盖写，只保留最新值");
        assertEquals(1, engine.findAllByPrefix("cfg:").size(), "覆盖写不会产生第二份数据");
    }

    @Test
    void putNullDeletes() {
        engine.put("tmp:1", "x");
        engine.put("tmp:1", null);
        assertFalse(engine.containsKey("tmp:1"), "put(key,null) 等价于删除");
    }

    @Test
    void incrIsAtomicUnderConcurrency() throws Exception {
        int threads = 4;
        int perThread = 25;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int t = 0; t < threads; t++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < perThread; i++) {
                        engine.incr("counter");
                    }
                } catch (Throwable e) {
                    errors.add(e);
                } finally {
                    done.countDown();
                }
            }, "zk-kv-incr-" + t);
            worker.setDaemon(true);
            worker.start();
        }
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "并发自增未在 60s 内完成");
        assertTrue(errors.isEmpty(), "并发自增抛出异常: " + errors);

        assertEquals(String.valueOf(threads * perThread), engine.get("counter"),
                "版本号 CAS 必须保证并发计数不丢：" + threads * perThread + " 次自增");
        assertEquals(threads * perThread + 1, engine.incr("counter"),
                "自增返回值是本次自增后的值（第 101 次返回 101）");
        assertEquals(String.valueOf(threads * perThread + 1), engine.get("counter"),
                "自增结果必须落盘，重新读取一致");
    }

    @Test
    void findAllByPrefixFiltersAndDecodesKeys() {
        engine.put("user:1", "alice");
        engine.put("user:2", "bob");
        engine.put("user/3", "carol");
        engine.put("order:1", "o-1");

        Map<String, String> users = engine.findAllByPrefix("user");
        assertEquals(3, users.size(), "user / user: 前缀命中三条: " + users.keySet());
        assertEquals("alice", users.get("user:1"));
        assertEquals("bob", users.get("user:2"));
        assertEquals("carol", users.get("user/3"), "key 里的 / 经编码存储，读回必须是原始 key");

        assertEquals(1, engine.findAllByPrefix("order:").size());
        assertTrue(engine.findAllByPrefix("absent:").isEmpty(), "无命中返回空表而不是报错");
    }

    @Test
    void missingRootYieldsEmptyPrefixResult() {
        ZookeeperKvEngine fresh = new ZookeeperKvEngine(client, "/never-created-kv");
        assertTrue(fresh.findAllByPrefix("any").isEmpty(), "根节点还不存在时前缀查询返回空表");
        assertNull(fresh.get("any"));
        assertFalse(fresh.containsKey("any"));
    }

    @Test
    void spiExtensionIsUsable() {
        Properties props = new Properties();
        props.setProperty("connectString", connectString);
        props.setProperty("root", "/spi-kv");
        props.setProperty("sessionTimeoutMs", "30000");
        KvEngine spi = ServiceProvider.of(KvEngine.class).getNewExtension("zookeeper", props);
        assertNotNull(spi, "SPI 名 zookeeper 应能取到实例");
        try {
            spi.put("spi:key", "spi-value");
            assertEquals("spi-value", spi.get("spi:key"), "SPI 取到的实例必须真的连上 ZooKeeper");
            assertEquals(1, spi.findAllByPrefix("spi:").size());
            assertTrue(spi.delete("spi:key"));
        } finally {
            if (spi instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                    // 关闭失败不影响断言
                }
            }
        }
    }
}
