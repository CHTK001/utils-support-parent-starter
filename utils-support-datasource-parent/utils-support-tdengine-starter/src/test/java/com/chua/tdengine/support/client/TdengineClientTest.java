package com.chua.tdengine.support.client;

import com.chua.tdengine.support.FakeTdengine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TdengineClient} 门户测试：真实 HTTP（本地 {@link FakeTdengine} 桩），
 * 只替换 TDengine taosAdapter；真实实例未实测。
 *
 * @author CH
 * @since 4.0.0.51
 */
class TdengineClientTest {

    /**
     * 桩
     */
    private FakeTdengine server;

    /**
     * 被测客户端
     */
    private TdengineClient client;

    /**
     * 起桩与客户端。
     *
     * @throws IOException 端口绑定失败
     */
    @BeforeEach
    void setUp() throws IOException {
        server = new FakeTdengine();
        client = TdengineClient.of(server.baseUrl(), "monitor", "root", "taosdata");
    }

    /**
     * 释放。
     */
    @AfterEach
    void tearDown() {
        client.close();
        server.close();
    }

    @Test
    void sqlParsesColumnMetaAndSendsBasicAuth() {
        server.onSql(sql -> FakeTdengine.success(List.of("id", "name"),
                List.of(FakeTdengine.row(1, "pump"))));

        TdengineResult result = client.sql("SELECT id, name FROM device");

        assertEquals(List.of("id", "name"), result.columns());
        assertEquals(1, result.rows().size());
        assertEquals(1, ((Number) result.rows().get(0).get(0)).intValue());
        assertEquals("pump", result.rows().get(0).get(1));
        String auth = server.authHeaders().get(0);
        assertTrue(auth.startsWith("Basic "));
        assertEquals("root:taosdata", new String(Base64.getDecoder()
                .decode(auth.substring("Basic ".length())), StandardCharsets.UTF_8));
    }

    @Test
    void errorBodyMapsToCode() {
        server.onSql(sql -> FakeTdengine.error(8, "Table does not exist"));

        TdengineException error = assertThrows(TdengineException.class,
                () -> client.sql("SELECT * FROM missing"));

        assertEquals(200, error.statusCode());
        assertEquals(8, error.code());
        assertTrue(error.getMessage().contains("Table does not exist"));
    }

    @Test
    void updateReturnsAffectedRows() {
        server.onSql(sql -> FakeTdengine.affected(3));

        assertEquals(3, client.update("INSERT INTO t VALUES (1)"));
    }

    @Test
    void schemalessWriteCarriesDbAndPrecision() {
        client.writeLineProtocol("cpu,monitor_id=7 usage=0.71 1713676800000", "ms");

        assertEquals(1, server.writeQueries().size());
        assertTrue(server.writeQueries().get(0).contains("db=monitor"));
        assertTrue(server.writeQueries().get(0).contains("precision=ms"));
        assertEquals("cpu,monitor_id=7 usage=0.71 1713676800000", server.writeBodies().get(0));
    }

    @Test
    void pingReflectsSqlAvailability() {
        assertTrue(client.ping());
        server.onSql(sql -> FakeTdengine.error(1, "boom"));
        assertFalse(client.ping());
    }

    @Test
    void normalizeUrlAddsDefaultPort() {
        assertEquals("http://127.0.0.1:6041", TdengineClient.normalizeUrl("127.0.0.1"));
        assertEquals("http://127.0.0.1:6041", TdengineClient.normalizeUrl("http://127.0.0.1/"));
        assertEquals("https://tdengine.example.com:6041", TdengineClient.normalizeUrl("https://tdengine.example.com"));
        assertEquals("http://127.0.0.1:6042", TdengineClient.normalizeUrl("127.0.0.1:6042"));
    }

    @Test
    void closedClientRejectsRequests() {
        client.close();
        assertThrows(IllegalStateException.class, () -> client.sql("SELECT 1"));
    }

    @Test
    void sqlParsesLegacy2xShape() {
        server.onSql(sql -> FakeTdengine.success2x(List.of("host", "value"),
                List.of(FakeTdengine.row("a", 1.5d))));

        TdengineResult result = client.sql("SELECT host, value FROM t");

        assertEquals(List.of("host", "value"), result.columns());
        assertEquals("a", result.rows().get(0).get(0));
        assertEquals(1.5d, ((Number) result.rows().get(0).get(1)).doubleValue());
    }

    @Test
    void httpErrorStatusMapsWithStatusCode() {
        server.sqlStatus(500);
        server.onSql(sql -> FakeTdengine.error(9, "internal error"));

        TdengineException error = assertThrows(TdengineException.class, () -> client.sql("SELECT 1"));

        assertEquals(500, error.statusCode());
        assertEquals(9, error.code());
    }

    @Test
    void schemalessWriteRejectsWhenDatabaseMissing() {
        TdengineClient noDb = TdengineClient.of(server.baseUrl(), null, "root", "taosdata");
        assertThrows(IllegalStateException.class,
                () -> noDb.writeLineProtocol("cpu usage=1.0 1", "ms"));
        noDb.close();
    }

    @Test
    void schemalessWriteErrorStatusMaps() {
        server.writeStatus(403);

        TdengineException error = assertThrows(TdengineException.class,
                () -> client.writeLineProtocol("cpu usage=1.0 1", "ms"));

        assertEquals(403, error.statusCode());
    }

    @Test
    void resultAsMapsKeepsNullCells() {
        server.onSql(sql -> FakeTdengine.success(List.of("a", "b"),
                List.of(FakeTdengine.row(1, null))));

        var maps = client.sql("SELECT a, b FROM t").asMaps();

        assertEquals(1, maps.size());
        assertEquals(1, ((Number) maps.get(0).get("a")).intValue());
        assertNull(maps.get(0).get("b"));
    }

    @Test
    void normalizeUrlHandlesBlank() {
        assertNull(TdengineClient.normalizeUrl(null));
        assertNull(TdengineClient.normalizeUrl("  "));
    }

    @Test
    void closedClientRejectsSchemalessWrite() {
        client.close();
        assertThrows(IllegalStateException.class,
                () -> client.writeLineProtocol("cpu usage=1.0 1", "ms"));
    }
}
