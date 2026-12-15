package com.chua.datasource.support.kv;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JdbcKvEngine} 门户测试：经 {@link com.chua.common.support.lang.datasource.kv.KvEngine}
 * 契约验证 CAS 原子语义（H2 MySQL 模式真表，与生产 MySQL 同走 ON DUPLICATE KEY 路径）。
 *
 * <p>断言落在业务结论：条件创建只成功一次、条件更新/删除必须值相等且未过期、
 * 过期键可被重新创建、ttl 保留语义。</p>
 */
class JdbcKvEngineTest {

    private JdbcDataSource ds;
    private JdbcKvEngine kv;

    @BeforeEach
    void setUp() throws Exception {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:jdbc-kv-cas-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        kv = new JdbcKvEngine(ds);
        kv.initialize();
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS sys_support_kv");
        }
    }

    @Test
    void compareAndSetSemantics() throws Exception {
        assertTrue(kv.supportsCompareAndSet());
        assertTrue(kv.supportsTtl());

        // 条件创建必须带 TTL（KvEngine 契约）
        assertThrows(IllegalArgumentException.class,
                () -> kv.compareAndSet("c1", null, "v1", null));
        assertTrue(kv.compareAndSet("c1", null, "v1", Duration.ofHours(1)));
        assertEquals("v1", kv.get("c1"));
        long remain = kv.ttl("c1");
        assertTrue(remain > 3500 && remain <= 3600, "创建后剩余应近 3600，实际 " + remain);

        // 已存在未过期：条件创建（expected=null）必须失败且不动原值
        assertFalse(kv.compareAndSet("c1", null, "v2", Duration.ofHours(1)));
        assertEquals("v1", kv.get("c1"));

        // 条件更新：值不符不更新，值符才更新；ttl 为空保留原过期
        assertFalse(kv.compareAndSet("c1", "wrong", "v2", null));
        assertEquals("v1", kv.get("c1"));
        assertTrue(kv.compareAndSet("c1", "v1", "v2", null));
        assertEquals("v2", kv.get("c1"));
        long remain2 = kv.ttl("c1");
        assertTrue(remain2 > 3500 && remain2 <= 3600,
                "ttl=null 更新应保留原过期，实际剩余 " + remain2);

        // 条件更新带新 TTL：过期被改写
        assertTrue(kv.compareAndSet("c1", "v2", "v3", Duration.ofMinutes(5)));
        long remain3 = kv.ttl("c1");
        assertTrue(remain3 > 290 && remain3 <= 300, "新 TTL 应近 300，实际 " + remain3);

        // 条件删除：值不符不删，值符才删
        assertFalse(kv.compareAndSet("c1", "wrong", null, null));
        assertEquals("v3", kv.get("c1"));
        assertTrue(kv.compareAndSet("c1", "v3", null, null));
        assertNull(kv.get("c1"), "条件删除成功后键不存在");

        // 删除不存在键的条件删除回 false（不抛）
        assertFalse(kv.compareAndSet("c1", "v3", null, null));
    }

    @Test
    void expiredKeyCanBeRecreated() throws Exception {
        assertTrue(kv.compareAndSet("c2", null, "v1", Duration.ofMillis(80)));
        Thread.sleep(160);
        assertNull(kv.get("c2"), "过期键读不到（惰性删除）");
        assertTrue(kv.compareAndSet("c2", null, "v2", Duration.ofHours(1)),
                "过期键必须可被条件创建重新占位");
        assertEquals("v2", kv.get("c2"));

        // 已过期键的条件更新（expected 非 null）不得命中：过期即不存在
        assertTrue(kv.compareAndSet("c3", null, "x1", Duration.ofMillis(80)));
        Thread.sleep(160);
        assertFalse(kv.compareAndSet("c3", "x1", "x2", null),
                "过期键的条件更新必须失败（与不存在同语义）");
    }

    @Test
    void concurrentCreateOnlyOneWins() throws Exception {
        int threads = 8;
        java.util.concurrent.ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(
                threads, threads, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>());
        java.util.List<java.util.concurrent.Future<Boolean>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> kv.compareAndSet("race", null, "w" + idx, Duration.ofHours(1))));
        }
        int wins = 0;
        for (java.util.concurrent.Future<Boolean> f : futures) {
            if (Boolean.TRUE.equals(f.get(30, java.util.concurrent.TimeUnit.SECONDS))) {
                wins++;
            }
        }
        pool.shutdown();
        assertEquals(1, wins, "并发条件创建必须恰一者成功，实际赢家数 " + wins);
        assertTrue(kv.get("race") != null && kv.get("race").startsWith("w"));
    }

    @Test
    void ttlValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> kv.compareAndSet("k", null, "v", Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> kv.compareAndSet("k", null, "v", Duration.ofMillis(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> kv.compareAndSet(null, null, "v", Duration.ofHours(1)));
    }
}
