package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.url.JdbcUrl;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Engine} CDC 能力门户测试：能力位与解析口径。
 *
 * <p>门户口径：调用方只经 {@code supportsCdc() / cdcEngine()} 与 {@code JdbcUrl.parse} 使用；
 * 无对应实现时必须明确 false/空，不得静默假装支持。</p>
 */
class CdcCapabilityPortalTest {

    @Test
    void nonJdbcEnginesDeclareNoCdc() {
        Engine memory = Engine.create("memory");
        assertNotNull(memory);
        assertFalse(memory.supportsCdc(), "内存引擎无 CDC 实现必须声明 false");
        assertTrue(memory.cdcEngine().isEmpty());

        Engine file = Engine.create("file");
        assertNotNull(file);
        assertTrue(file.supportsCdc(), "file 引擎按别名解析到分段追尾实现后应声明支持 CDC");
        assertTrue(file.cdcEngine().isPresent());
    }

    @Test
    void cdcEngineSpiResolvesByProtocolWhenPresent() {
        // debezium 模块在 classpath 时 mysql/postgresql/sqlserver 可解析；不在时为空（不装即降级）
        var mysql = ServiceProvider.of(CdcEngine.class).getExtension("mysql");
        if (mysql != null) {
            assertEquals("mysql-binlog", mysql.kind());
            assertTrue(mysql.supports("mysql"));
            assertFalse(mysql.supports("oracle"));
        }
        var redis = ServiceProvider.of(CdcEngine.class).getExtension("redis");
        if (redis != null) {
            assertTrue(redis.supports("redis"));
            assertTrue(redis.supports("valkey"));
        }
    }

    @Test
    void jdbcUrlParsesCommonForms() {
        JdbcUrl.Parsed std = JdbcUrl.parse("jdbc:mysql://127.0.0.1:3306/engine_accept?useSSL=false");
        assertEquals("mysql", std.protocol());
        assertEquals("127.0.0.1", std.host());
        assertEquals(3306, std.port());
        assertEquals("engine_accept", std.database());
        assertEquals("?useSSL=false", std.tail());

        JdbcUrl.Parsed withUser = JdbcUrl.parse("jdbc:postgresql://user:secret@db.internal:5432/app");
        assertEquals("postgresql", withUser.protocol());
        assertEquals("db.internal", withUser.host());
        assertEquals(5432, withUser.port());
        assertEquals("app", withUser.database());

        JdbcUrl.Parsed noPort = JdbcUrl.parse("jdbc:mysql://localhost/mydb");
        assertEquals(-1, noPort.port());
        assertEquals("localhost", noPort.host());

        JdbcUrl.Parsed oracle = JdbcUrl.parse("jdbc:oracle:thin:@localhost:1521:ORCL");
        assertEquals("oracle", oracle.protocol());
        assertEquals("localhost", oracle.host());
        assertEquals(1521, oracle.port());
        assertEquals("ORCL", oracle.database());

        JdbcUrl.Parsed ipv6 = JdbcUrl.parse("jdbc:postgresql://[::1]:5432/db");
        assertEquals("[::1]", ipv6.host());
        assertEquals(5432, ipv6.port());

        // SQL Server 是分号属性串，库名在 databaseName= 里（按 / 拆会连端口都解析失败）
        JdbcUrl.Parsed sqlserver = JdbcUrl.parse(
                "jdbc:sqlserver://db.internal:1433;databaseName=cdc_test;encrypt=false;trustServerCertificate=true");
        assertEquals("sqlserver", sqlserver.protocol());
        assertEquals("db.internal", sqlserver.host());
        assertEquals(1433, sqlserver.port());
        assertEquals("cdc_test", sqlserver.database());
        assertTrue(sqlserver.tail().contains("encrypt=false"));

        // 旧写法 database= 同样要认
        JdbcUrl.Parsed sqlserverLegacy = JdbcUrl.parse("jdbc:sqlserver://db.internal;database=legacy_db");
        assertEquals(-1, sqlserverLegacy.port());
        assertEquals("legacy_db", sqlserverLegacy.database());
    }

    @Test
    void jdbcUrlRejectsMalformed() {
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse(null));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("mysql://localhost/db"));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://:3306/db"));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://localhost:notaport/db"));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:sqlserver://localhost:notaport;databaseName=db"));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:sqlserver://;databaseName=db"));
    }

    @Test
    void fileEngineExposesCdcBySegmentTail() throws Exception {
        Engine file = Engine.create("file");
        assertNotNull(file);
        assertTrue(file.supportsCdc(), "file 引擎应能按别名解析到 CDC 实现（分段追尾）");
        CdcEngine cdc = file.cdcEngine().orElseThrow();

        Path base = Files.createTempDirectory("file-cdc");
        Path dir = base.resolve("orders.csv.d");
        Files.createDirectories(dir);
        Path part = dir.resolve("part-000000001.jsonl");
        Files.writeString(part, "{\"id\":1,\"name\":\"a\"}" + "\n", StandardCharsets.UTF_8);

        List<CdcEvent> events = new CopyOnWriteArrayList<>();
        cdc.subscribe(base.resolve("orders.csv").toString(), null, null, Set.of("orders"), null, events::add);
        try {
            Files.writeString(part, "{\"id\":2,\"name\":\"b\"}" + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            long deadline = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < deadline && events.size() < 2) {
                Thread.sleep(100);
            }
            assertEquals(2, events.size(), "两行追加应产生两个 INSERT 事件");
            assertEquals("INSERT", events.get(0).op());
            assertEquals("orders", events.get(0).table());
            assertEquals("a", events.get(0).after().get("name"));
            assertEquals(2, ((Number) events.get(1).after().get("id")).intValue());
            assertNotNull(cdc.position(), "位点应随追加推进");
        } finally {
            cdc.stop();
        }
    }
}
