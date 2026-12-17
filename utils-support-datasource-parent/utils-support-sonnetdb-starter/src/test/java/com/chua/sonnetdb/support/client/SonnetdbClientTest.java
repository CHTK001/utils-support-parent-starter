package com.chua.sonnetdb.support.client;

import com.chua.sonnetdb.support.FakeSonnetdb;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SonnetdbClient} 门户测试：真实走 HTTP（本地 {@link FakeSonnetdb} 桩），
 * 只替换外部数据库本身；真实 SonnetDB 服务端行为属未实测。
 *
 * @author CH
 * @since 4.0.0.51
 */
class SonnetdbClientTest {

    /**
     * 本地桩
     */
    private FakeSonnetdb server;

    /**
     * 被测客户端
     */
    private SonnetdbClient client;

    /**
     * 起桩与客户端。
     *
     * @throws IOException 端口绑定失败
     */
    @BeforeEach
    void setUp() throws IOException {
        server = new FakeSonnetdb();
        client = SonnetdbClient.of(new SonnetdbSettings(
                server.baseUrl() + "/metrics", null, "tk", null, null, null, null));
    }

    /**
     * 释放客户端与桩。
     */
    @AfterEach
    void tearDown() {
        client.close();
        server.close();
    }

    @Test
    void sqlParsesNdjsonAndSendsBearer() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("id", "name"),
                List.of(FakeSonnetdb.row(1, "pump"), FakeSonnetdb.row(2, null)))));

        SonnetdbSqlResult result = client.sql("SELECT id, name FROM devices");

        assertEquals(List.of("id", "name"), result.columns());
        assertEquals(2, result.rows().size());
        assertEquals(1L, ((Number) result.rows().get(0).get(0)).longValue());
        assertEquals("pump", result.rows().get(0).get(1));
        assertNull(result.rows().get(1).get(1));
        assertEquals(-1, result.recordsAffected());
        assertEquals(2, result.asMaps().get(1).size());
        assertEquals("Bearer tk", server.authHeaders().get(0));
        assertTrue(server.statements().get(0).startsWith("SELECT id, name FROM devices"));
    }

    @Test
    void basicAuthWhenUsernameConfigured() {
        client.close();
        server.authHeaders().clear();
        client = SonnetdbClient.of(new SonnetdbSettings(
                server.baseUrl() + "/metrics", null, null, "admin", "pwd", null, null));

        assertTrue(client.ping());
        String header = server.authHeaders().get(0);
        assertTrue(header.startsWith("Basic "));
        String decoded = new String(Base64.getDecoder().decode(header.substring("Basic ".length())),
                StandardCharsets.UTF_8);
        assertEquals("admin:pwd", decoded);
    }

    @Test
    void httpErrorMapsToStatusAndCode() {
        server.onSql(sql -> FakeSonnetdb.Reply.error(404, "db_not_found", "数据库不存在。"));

        SonnetdbException error = assertThrows(SonnetdbException.class,
                () -> client.sql("SELECT 1"));

        assertEquals(404, error.statusCode());
        assertEquals("db_not_found", error.errorCode());
    }

    @Test
    void streamErrorLineFailsEvenOn200() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(
                "{\"error\":\"sql_error\",\"message\":\"Unknown table 'devices'\"}\n"));

        SonnetdbException error = assertThrows(SonnetdbException.class,
                () -> client.sql("SELECT * FROM devices"));

        assertEquals(200, error.statusCode());
        assertEquals("sql_error", error.errorCode());
    }

    @Test
    void missingEndIsIncompleteResult() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(
                "{\"type\":\"meta\",\"columns\":[\"v\"]}\n[1]\n"));

        SonnetdbException error = assertThrows(SonnetdbException.class, () -> client.sql("SELECT 1 AS v"));

        assertEquals("incomplete_result", error.errorCode());
        assertTrue(error.getMessage().contains("end"));
    }

    @Test
    void pingReflectsHealthEndpoint() {
        assertTrue(client.ping());
        server.healthStatus(503);
        assertFalse(client.ping());
    }

    @Test
    void createDatabaseDistinguishesCreatedAndExisting() {
        assertTrue(client.createDatabase("metrics"));
        server.createStatus(200);
        assertFalse(client.createDatabase("metrics"));
        assertTrue(server.createBodies().get(0).contains("metrics"));
    }

    @Test
    void lineProtocolWriteCarriesDatabaseAndPrecision() {
        client.writeLineProtocol("cpu,host=a usage=1.0 1713676800000", "ms");

        assertEquals(1, server.writeQueries().size());
        assertTrue(server.writeQueries().get(0).contains("db=metrics"));
        assertTrue(server.writeQueries().get(0).contains("precision=ms"));
        assertEquals("cpu,host=a usage=1.0 1713676800000", server.writeBodies().get(0));
    }

    @Test
    void updateReturnsRecordsAffected() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(3)));

        assertEquals(3, client.update("INSERT INTO devices (id) VALUES (1), (2), (3)"));
    }

    @Test
    void closedClientRejectsRequests() {
        client.close();
        assertThrows(IllegalStateException.class, () -> client.sql("SELECT 1"));
    }

    @Test
    void queryReturnsRowMaps() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("host", "usage"),
                List.of(FakeSonnetdb.row("server-01", 0.71d)))));

        List<Map<String, Object>> rows = client.query("SELECT host, usage FROM cpu");

        assertEquals(1, rows.size());
        assertEquals("server-01", rows.get(0).get("host"));
        assertEquals(0.71d, ((Number) rows.get(0).get("usage")).doubleValue());
    }

    @Test
    void executeFrameSendsFrameAndReturnsAffected() {
        server.onFrame(call -> SonnetdbFrame.encodeResponse(call.streamId(), 2L));

        long affected = client.executeFrame("INSERT INTO devices (id) VALUES (?)", 5L);

        assertEquals(2L, affected);
        assertEquals(1, server.frameCalls().size());
        FakeSonnetdb.FrameCall call = server.frameCalls().get(0);
        assertEquals("metrics", call.database());
        assertEquals("INSERT INTO devices (id) VALUES (?)", call.sql());
    }

    @Test
    void executeFrameErrorFrameMapsToException() {
        server.onFrame(call -> SonnetdbFrame.encodeError(call.streamId(),
                "unsupported_capability", "只读查询请走 REST"));

        SonnetdbException error = assertThrows(SonnetdbException.class,
                () -> client.executeFrame("SELECT 1"));

        assertEquals(200, error.statusCode(), error.getMessage());
        assertEquals("unsupported_capability", error.errorCode());
        assertTrue(error.getMessage().contains("只读查询请走 REST"));
    }

    @Test
    void transactionCommitsStatements() {
        SonnetdbTransaction transaction = client.beginTransaction(SonnetdbIsolation.SERIALIZABLE);

        assertEquals("tx-0001", transaction.id());
        assertEquals(SonnetdbIsolation.SERIALIZABLE, transaction.isolation());
        assertEquals(List.of("serializable"), server.isolationHeaders());
        assertEquals(1, transaction.execute("INSERT INTO devices (id) VALUES (1)"));

        transaction.commit();

        assertEquals("commit", transaction.state());
        assertTrue(server.transactionRequests().contains("POST /v1/db/metrics/sql/transactions"));
        assertTrue(server.transactionRequests()
                .contains("POST /v1/db/metrics/sql/transactions/tx-0001/commit"));
        assertEquals("INSERT INTO devices (id) VALUES (1)", server.transactionStatements().get(0));
    }

    @Test
    void transactionCloseRollsBack() {
        SonnetdbTransaction transaction = client.beginTransaction();

        transaction.close();

        assertEquals("rollback", transaction.state());
        assertTrue(server.transactionRequests()
                .contains("POST /v1/db/metrics/sql/transactions/tx-0001/rollback"));
        assertEquals(List.of("read_committed"), server.isolationHeaders());
    }

    @Test
    void transactionRejectsStatementsAfterCommit() {
        SonnetdbTransaction transaction = client.beginTransaction();
        transaction.commit();

        assertThrows(IllegalStateException.class,
                () -> transaction.sql("INSERT INTO devices (id) VALUES (2)"));
    }

    @Test
    void transactionRefreshesServerState() {
        SonnetdbTransaction transaction = client.beginTransaction();
        server.transactionState("unknown");

        assertEquals("unknown", transaction.refreshState());
    }
}
